// @vitest-environment jsdom
// @vitest-environment-options { "url": "http://127.0.0.1:5174/shelly-wall-display-xl" }
// Connect stops while Kiln only reads the panel's Loader: what the person is told to do, and which reason is counted.
// The real session, flow, recipe and WebUSB code, with the panel on a simulated USB port (usb-loader.ts).
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { LoaderNotStarted, LoaderStopped, webRockUsb } from '@glassworks/kiln-core';
import { kilnFrame as panel } from '@glassworks/sonoff-nspanel-pro-120-installer/kiln';
import { kilnSim as panelSim } from '@glassworks/sonoff-nspanel-pro-120-installer/sim';
import { kilnFrame as x2iFrame } from '@glassworks/shelly-wall-display-x2i-installer/kiln';
import { kilnSim as x2iSim } from '@glassworks/shelly-wall-display-x2i-installer/sim';
import { SIM_LAYOUT, temporaryLoader, xlRecipe } from '@glassworks/shelly-wall-display-xl-installer';
import { fakeXl } from '@glassworks/shelly-wall-display-xl-installer/fakes';
import { kilnFrame } from '@glassworks/shelly-wall-display-xl-installer/kiln';
import { Session, type SessionDeps } from '../src/wizard/session';
import { Wizard } from '../src/wizard/Wizard';
import { frame as s1Frame } from './s1-frame';
import { explain } from '../src/wizard/explain';
import { demoSession, enterDemo } from '../src/wizard/demo';
import { registry } from '../src/wizard/registry';
import { initial, reduce } from '../src/wizard/state';
import { englishKilnT, failureAdvice } from '../src/wizard/truth';
import { CheckDetails, StoppedInstall } from '../src/report/CheckDetails';
import { shareInstalls } from '../src/report/installs';
import { forgetTries, noteStop } from '../src/report/tries';
import { UsbPanel, type LoaderFaults, type PluggedAs } from './usb-loader';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

const counted: Record<string, unknown>[] = [];
let sessions: Session[] = [];
beforeEach(() => {
  counted.length = 0;
  localStorage.clear();
  sessionStorage.clear();
  forgetTries();
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'Date'] });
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

async function bench(first: { as?: PluggedAs; faults?: LoaderFaults; productId?: number; noKey?: boolean; denied?: boolean; ownLoader?: boolean } = {}) {
  const xl = await fakeXl({ layout: SIM_LAYOUT });
  const at = { panel: new UsbPanel(xl.device, first.as, first.faults, first.productId) };
  if (first.denied) Object.assign(at.panel, { open: async () => { throw new DOMException("Failed to execute 'open' on 'USBDevice': Access denied.", 'SecurityError'); } });
  Object.defineProperty(navigator, 'usb', {
    configurable: true,
    value: { requestDevice: async () => at.panel.usb, getDevices: async () => [], addEventListener() {}, removeEventListener() {} },
  });
  const usb = webRockUsb(SIM_LAYOUT, temporaryLoader);
  const recipe = xlRecipe({ layout: SIM_LAYOUT });
  const unlocked = vi.fn(() => (first.ownLoader ? Promise.resolve() : new Promise<void>(() => {}))); // the first write: far enough for these tests
  const session = new Session({
    recipe: { ...recipe, fel: { ...recipe.fel, boot: unlocked } } as unknown as SessionDeps['recipe'],
    frame: kilnFrame, simulated: true,
    devices: { knownFastboot: first.ownLoader ? async () => { throw new LoaderNotStarted('the device didn\'t start Kiln\'s temporary loader'); } : usb.knownInstaller, requestFastboot: usb.requestInstaller, knownAdb: async () => undefined, requestAdb: () => new Promise(() => {}) },
    requestFel: (before?: () => Promise<void>) => usb.requestLoader(before),
    asset: async () => new Uint8Array(4), hasAsset: async () => false,
    backups: { save: async (_m: unknown, files: unknown[]) => { kept = files; }, files: async () => kept, original: async () => undefined },
    loadKey: async () => { if (first.noKey) throw new Error('any reason at all'); return { publicKey: 'QAAAAtest kiln@test' }; }, openTab: () => null, confirm: () => true, download: () => {},
  } as unknown as SessionDeps);
  let kept: unknown[] = [];
  sessions.push(session);
  /** The Connect click, until Kiln stops or is about to write. */
  const connect = async () => {
    session.store.dispatch({ type: 'go', screen: 'connect', flow: 'install' });
    const before = unlocked.mock.calls.length;
    void session.connectFel();
    for (let i = 0; i < 3000 && session.store.state.screen !== 'error' && unlocked.mock.calls.length === before; i++) {
      await new Promise((r) => { setImmediate(r); });
      await vi.advanceTimersByTimeAsync(50);
    }
    return session.store.state.screen === 'error' ? 'stopped' : 'about to write';
  };
  return { session, connect, at, xl, plug: (as?: PluggedAs, faults?: LoaderFaults) => { at.panel = new UsbPanel(xl.device, as, faults); } };
}

const STOPS: [string, Parameters<typeof bench>[0], string][] = [
  ['the Loader stops answering', { faults: { silentFrom: 20 } }, 'usbSilent'],
  ['an answer comes too late', { faults: { late: 20 } }, 'usbSilent'],
  ['a transfer breaks', { faults: { breaks: 20 } }, 'usbLost'],
  ['the Loader refuses a command', { faults: { refuses: true } }, 'loaderRefused'],
];

describe('Connect stops while it only reads the Loader', () => {
  it.each(STOPS)('%s: the page starts with what to do, and the reason is counted by name', async (_name, first, reason) => {
    const b = await bench(first);
    expect(await b.connect()).toBe('stopped');
    expect(counted).toEqual([{ frame: 'shelly-wall-display-xl', result: 'failure', phase: 'boot', reason, last: 'connected', step: 'read', try: 1, system: 'other', detail: expect.stringContaining('USB 2207:') }]);
    render(<Wizard session={b.session} frame={kilnFrame} base="/shelly-wall-display-xl" />);
    expect(screen.getByRole('heading', { level: 2 }).textContent).toBe('Unplug your panel, then start again');
    const steps = screen.getByRole('list', { name: 'Recovery mode steps' });
    expect([...steps.querySelectorAll('li')].map((li) => li.textContent)).toEqual([
      expect.stringContaining('Power the panel off'), expect.stringContaining('Hold the top end of the upper bezel button'),
      expect.stringContaining('data cable in'), expect.stringContaining('Let go after about 2 seconds'),
    ]);
    // one advice on hubs, the panel's own: it needs a powered one or its base when the screen comes on
    expect(document.body.textContent).toContain('powered 5 V / 3 A USB hub');
    expect(document.body.textContent).not.toMatch(/not a hub|instead of a hub|not through a hub/);
    expect(document.body.textContent).toContain('nothing was written');
    // it was in its Loader: nothing about a panel that never got there
    expect(document.body.textContent).not.toContain('No command');
  });

  it('counts the missing answer separately from the MaskROM hint', async () => {
    const b = await bench({ as: 'maskrom', productId: 0x330d });
    expect(await b.connect()).toBe('stopped');
    expect(counted).toEqual([{ frame: kilnFrame.id, result: 'failure', phase: 'boot', reason: 'maskromSilent', last: 'connected', step: 'read', try: 1, system: 'other', detail: expect.stringContaining('USB 2207:') }]);
    render(<Wizard session={b.session} frame={kilnFrame} base="/shelly-wall-display-xl" />);
    expect(screen.getByRole('heading', { level: 2 }).textContent).toBe('Disconnect all power, including USB');
    const steps = screen.getByRole('list', { name: 'Recovery mode steps' });
    expect(steps.textContent).toMatch(/Power the panel off.*upper bezel button.*USB-C to USB-A.*2 seconds/);
    expect(document.body.textContent).toContain('powered 5 V / 3 A USB hub');
  });

  it.each([
    ['error-maskrom', true],
    ['error-maskrom-again', true],
    ['error-maskrom-again', false],
    ['error-maskrom', false],
  ] as const)('%s: reconnect the open panel safely (reports available: %s)', async (which, reportsAvailable) => {
    if (!reportsAvailable) vi.stubGlobal('location', new URL('http://localhost:5174/sonoff-nspanel-pro-120'));
    const demo = { frame: panel, sim: panelSim };
    const session = demoSession(demo, which);
    sessions.push(session as Session);
    await enterDemo(session, demo, which);
    render(<Wizard session={session} frame={panel} base="/sonoff-nspanel-pro-120" />);
    const steps = screen.getByRole('list', { name: 'Recovery mode steps' });
    expect(steps.textContent).toMatch(/UBOOT and GND.*RST.*3–5 seconds/);
    expect(steps.textContent).not.toContain('screws');
    expect(document.body.textContent).toContain('rear power box disconnected');
    expect(document.body.textContent).toContain('nothing was written');
    expect(document.body.textContent).toContain("your panel may be in a mode Kiln can't read");
    expect(document.querySelector('#fix-h')?.parentElement?.textContent?.includes('send us the report')).toBe(reportsAvailable);
    expect(document.querySelector('.visually-hidden[aria-live]')?.textContent?.includes('send us the report')).toBe(reportsAvailable);
    expect(screen.queryByRole('link', { name: 'Get help' })).toBeNull();
    expect(screen.getByRole('button', { name: 'More help' })).toBeTruthy();
    const retry = screen.getByRole('button', { name: 'Try again' });
    const report = screen.queryByRole('button', { name: 'See the report' });
    if (which === 'error-maskrom-again' && reportsAvailable) {
      expect(report?.classList.contains('ember')).toBe(true);
      expect(retry.classList.contains('ghost')).toBe(true);
    } else {
      expect(report).toBeNull();
      expect(retry.classList.contains('ember')).toBe(true);
    }
    registry.set({ base: '/sonoff-nspanel-pro-120', name: 'NSPanel', session, frame: panel });
    await act(async () => { fireEvent.click(retry); });
    expect(session.store.state.screen).toBe('connect');
    // the saved failure log gives the advice the screen gave
    expect(registry.lastFailure()?.summary?.includes('send us the report')).toBe(reportsAvailable);
  });

  it.each([0x0001, 0x0006, 0x0007, 0x0011])('a panel that still runs Android (2207:%s) is refused before Kiln opens it', async (productId) => {
    const b = await bench({ as: 'android', productId });
    expect(await b.connect()).toBe('stopped');
    expect(b.at.panel.opens).toBe(0);
    expect(b.at.panel.transfers).toEqual([]);
    expect(counted).toEqual([{ frame: 'shelly-wall-display-xl', result: 'failure', phase: 'connect', reason: 'stillAndroid', last: 'connected', step: 'pick', try: 1, system: 'other', detail: expect.stringContaining('USB 2207:') }]);
    render(<Wizard session={b.session} frame={kilnFrame} base="/shelly-wall-display-xl" />);
    expect(screen.getByRole('heading', { level: 2 }).textContent).toBe('Put your panel in recovery mode first');
    expect(screen.getByRole('list', { name: 'Recovery mode steps' }).textContent).toContain('Hold the top end of the upper bezel button');
    expect(document.body.textContent).toContain('No command');
    b.plug();
    expect(await b.connect()).toBe('about to write');
  });

  it('a wrong pick after a run that saved its backup says nothing of that run', async () => {
    const b = await bench({ as: 'android' });
    b.session.store.dispatch({ type: 'backup', backup: { id: 'shelly-xl-backup-1', created: '2026-12-30T00:00:00Z', bootWasPatched: false, files: [] } });
    expect(b.session.store.state.backupSavedThisRun).toBe(true);
    expect(await b.connect()).toBe('stopped');
    expect(counted[0]).toMatchObject({ reason: 'stillAndroid', last: 'connected' });
  });

  it('a panel this computer doesn\'t let the browser open is counted too, with the step', async () => {
    const b = await bench({ denied: true });
    expect(await b.connect()).toBe('stopped');
    expect(counted).toEqual([{ frame: 'shelly-wall-display-xl', result: 'failure', phase: 'connect', reason: 'usbDenied', last: 'connected', step: 'open', try: 1, system: 'other', detail: expect.stringContaining('USB 2207:') }]);
    expect(await b.connect()).toBe('stopped');
    expect(counted[1]).toMatchObject({ reason: 'usbDenied', try: 2 });
  });

  it('gives "loader did not start" as the reason only once the panel came back without it', async () => {
    const b = await bench({ ownLoader: true });
    expect(await b.connect()).toBe('about to write');
    // until Kiln asks for a click: by then the panel came back, again and again, with its own loader
    // (by the real clock: hashing on a busy computer takes its own time, whatever the simulated one says)
    for (const end = performance.now() + 20_000; performance.now() < end && !b.session.store.state.ask;) { await new Promise((r) => { setImmediate(r); }); await vi.advanceTimersByTimeAsync(50); }
    expect(b.session.store.state.ask).toBeDefined();
    expect(counted).toEqual([]); // still waiting for it
    b.session.close();
    await vi.advanceTimersByTimeAsync(0);
    expect(counted).toEqual([expect.objectContaining({ result: 'failure', phase: 'boot', reason: 'loaderStart', step: 'return', try: 1 })]);
  }, 25_000);

  it('a command refusal outweighs a MaskROM hint when choosing advice', async () => {
    const b = await bench({ faults: { refuses: true }, productId: 0x330d });
    Object.defineProperty(b.at.panel, 'usbVersionSubminor', { value: 0 });
    expect(await b.connect()).toBe('stopped');
    expect(counted[0]?.reason).toBe('maskromRefused');
    expect(b.session.store.state.failure?.startOver).toBe('again');
  });

  it('a Loader that answers is never refused for its MaskROM bit', async () => {
    const b = await bench();
    Object.defineProperty(b.at.panel, 'usbVersionSubminor', { value: 0 });
    expect(await b.connect()).toBe('about to write');
    expect(counted).toEqual([]);
  });

  it.each<[string, LoaderFaults]>([
    ['came too late', { late: 20 }], ['broke off', { breaks: 20 }],
    ['broke off on the slowest panel', { breaks: 20, slow: true }], ['comes in two parts', { breaks: 20, statusLater: 1 }],
    ['lands in the middle of the second question', { breaks: 20, statusLater: 2 }],
  ])('an answer that %s doesn\'t stop the next try, without unplugging', async (_name, faults) => {
    const b = await bench({ faults });
    expect(await b.connect()).toBe('stopped');
    await vi.advanceTimersByTimeAsync(15_000);
    expect(await b.connect()).toBe('about to write');
    expect(b.session.store.state.log.join('\n')).toMatch(/read away \d+ bytes of an earlier answer/);
  });

  it('a healthy panel gets not one transfer more, and is opened once', async () => {
    const b = await bench();
    expect(await b.connect()).toBe('about to write');
    expect(b.at.panel.opens).toBe(1);
    const { transfers } = b.at.panel;
    // one command, its data and its status each: chip info, the partition table, both 2 MiB loader copies in 64 KiB reads
    expect(transfers.filter((x) => x === 'out')).toHaveLength(1 + 1 + 2 * 32);
    expect(transfers.filter((x) => x === 'in')).toHaveLength(2 * (1 + 1 + 2 * 32));
  });

  it('its first answer comes just after Kiln stopped waiting: read away, and asked once more', async () => {
    const b = await bench({ faults: { firstAfter: 10_800 } });
    expect(await b.connect()).toBe('about to write');
    expect(counted).toEqual([]);
  });

  it.each(['gone', 'claimed'] as const)('the panel can\'t be opened again (%s): the connection is lost, and nothing stays open', async (reopen) => {
    const b = await bench({ faults: { refuses: true, reopen } });
    expect(await b.connect()).toBe('stopped');
    expect(counted[0]).toMatchObject({ phase: 'boot', reason: 'usbLost' });
    expect(b.at.panel.opened).toBe(false);
    expect(b.at.panel.transfers.filter((x) => x === 'out')).toHaveLength(1);
  });

  it.each(['silent', 'maskrom'] as const)('nothing left to read (%s): it stops as before, half a second later at most', async (how) => {
    const b = await bench(how === 'maskrom' ? { as: 'maskrom' } : { faults: { silentFrom: 1 } });
    const from = Date.now();
    expect(await b.connect()).toBe('stopped');
    expect(Date.now() - from).toBeLessThan(11_500);
    expect(counted[0]?.reason).toBe(how === 'maskrom' ? 'maskromSilent' : 'usbSilent');
  });

  it('a browser that has no key for the panel is counted as that, whatever it says', async () => {
    const b = await bench({ noKey: true });
    expect(await b.connect()).toBe('stopped');
    expect(counted[0]).toMatchObject({ phase: 'boot', reason: 'browserKey', last: 'connected' });
    expect(b.at.panel.transfers).toEqual([]);
  });

  it('plugged in again, the next try goes on', async () => {
    const b = await bench({ faults: { late: 20 } });
    expect(await b.connect()).toBe('stopped');
    b.plug();
    expect(await b.connect()).toBe('about to write');
  });
});

describe('the private report after a second stop', () => {
  const show = (b: Awaited<ReturnType<typeof bench>>) => { cleanup(); render(<Wizard session={b.session} frame={kilnFrame} base="/shelly-wall-display-xl" />); };
  const card = () => screen.queryByText('Stopped again? We can take a look');

  it('is offered in a card, shows every line first, and sends nothing before the tap on send', async () => {
    const b = await bench({ faults: { silentFrom: 1 } });
    const reports: { op?: string; facts?: Record<string, unknown> }[] = [];
    const { fetch } = globalThis;
    vi.stubGlobal('fetch', async (url: string, init: RequestInit) => {
      if (!url.includes('/kiln-reports')) return fetch(url, init);
      reports.push(JSON.parse(String(init.body)) as typeof reports[number]);
      return new Response('{}', { status: 503 });
    });
    expect(await b.connect()).toBe('stopped');
    show(b);
    expect(card()).toBeNull();
    expect(screen.getAllByRole('button', { name: 'Review for Gather' })).toHaveLength(1);
    expect(await b.connect()).toBe('stopped');
    show(b);
    expect(card()).not.toBeNull();
    expect(screen.queryByRole('button', { name: 'Review for Gather' })).toBeNull(); // offered once, not twice
    await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'See the report' })); });
    const dialog = screen.getByRole('dialog');
    const about = screen.getByText(/^The report is in English so the maintainers can read it\./);
    expect(about.compareDocumentPosition(document.querySelector('.report-preview')!)).toBe(Node.DOCUMENT_POSITION_FOLLOWING); // said before the text
    for (const line of ['First read · No answer over USB', 'Try · 2 tries', 'Computer · Other system']) expect(dialog.textContent).toContain(line);
    expect(reports).toEqual([]);
    await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Send privately to Gather' })); for (const end = performance.now() + 10_000; !reports.length && performance.now() < end;) await new Promise((r) => { setImmediate(r); }); });
    expect(reports[0]?.facts).toMatchObject({ frame: 'shelly-wall-display-xl', stop: { reason: 'usbSilent', step: 'read', try: 2, system: 'other' } });
    expect(reports[0]?.facts).not.toHaveProperty('contact');
  });

  it('is offered with sharing off too, without a try number', async () => {
    shareInstalls(false);
    const b = await bench({ faults: { silentFrom: 1 } });
    await b.connect();
    await b.connect();
    show(b);
    await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'See the report' })); });
    expect(screen.getByRole('dialog').textContent).toContain('First read · No answer over USB');
    expect(screen.getByRole('dialog').textContent).not.toContain('Try ·');
    expect(counted).toEqual([]);
    shareInstalls(true);
  });

  it('isn\'t offered on Undo, where those stops say nothing', async () => {
    const b = await bench();
    noteStop(kilnFrame.id);
    noteStop(kilnFrame.id);
    const failure = explain(new Error('x'), 3, 'none');
    render(<><CheckDetails again session={b.session} failure={failure} flow="undo" /><CheckDetails session={b.session} failure={failure} flow="undo" /></>);
    expect(card()).toBeNull();
    await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Review for Gather' })); });
    expect(screen.getByRole('dialog').textContent).not.toMatch(/No answer over USB|Computer ·/);
    expect(screen.queryByText(/^The report is in English/)).toBeNull(); // its report has no try, system or version
  });

  it('on the pages without a wizard: a card above, or the link, never both', () => {
    const page = () => { cleanup(); render(<><StoppedInstall again frame={kilnFrame.id} log={['a line']} /><StoppedInstall frame={kilnFrame.id} log={['a line']} /></>); };
    noteStop(kilnFrame.id);
    page();
    expect(card()).toBeNull();
    expect(screen.getAllByRole('button')).toHaveLength(1);
    noteStop(kilnFrame.id);
    page();
    expect(card()).not.toBeNull();
    expect(screen.getAllByRole('button').map((x) => x.textContent)).toEqual(['See the report']);
  });
});

describe('a panel with two ways into recovery mode', () => {
  const stopped = (why: 'android' | 'silent', method?: string, maskromHint = false) => {
    const s = { ...initial(), screen: 'error' as const, failure: explain(new LoaderStopped(why, 'USB read timed out after 10 s', { maskromHint }), why === 'android' ? 1 : 2, 'none') };
    return { s: method ? reduce(s, { type: 'recovery-method', id: method }) : s, frame: x2iFrame };
  };
  it.each([['android', false], ['silent', false], ['silent', true]] as const)('%s (MaskROM hint: %s): shows the way the person chose, up to where Kiln takes over', (why, hint) => {
    const own = (method?: string) => { const { s, frame } = stopped(why, method, hint); return failureAdvice(s, 'win', frame, englishKilnT, (x) => x); };
    expect(own().startOver).toEqual({ title: 'Shelly firmware before 2.8.6 (USB only)', steps: x2iFrame.recoveryMethods![0]!.steps!.slice(0, 3) });
    expect(own('bridge').startOver).toEqual({ title: 'Any firmware version (requires a 220 kΩ resistor)', steps: x2iFrame.recoveryMethods![1]!.steps });
    expect(own('no such way').startOver?.title).toBe('Shelly firmware before 2.8.6 (USB only)');
  });

  it('is on the page, and Try again keeps the choice', async () => {
    const session = demoSession({ frame: x2iFrame, sim: x2iSim }, 'error-no-answer');
    sessions.push(session as Session);
    await enterDemo(session, { frame: x2iFrame, sim: x2iSim }, 'error-no-answer');
    session.store.dispatch({ type: 'recovery-method', id: 'bridge' });
    render(<Wizard session={session} frame={x2iFrame} base="/shelly-wall-display-x2i" />);
    const steps = screen.getByRole('list', { name: 'Recovery mode steps' });
    expect(steps.querySelectorAll('li')).toHaveLength(4);
    expect(document.body.textContent).toContain('Any firmware version (requires a 220 kΩ resistor)');
    await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Try again' })); });
    expect(screen.getByRole('radio', { name: /Any firmware version/ })).toHaveProperty('ariaChecked', 'true');
  });

  it('is read out with the rest, without its markup', () => {
    const { s, frame } = stopped('silent', 'bridge');
    const said = failureAdvice(s, 'win', frame, englishKilnT, (x) => x).announceBody;
    expect(said).toContain('Hold a 220 kΩ resistor (220–270 kΩ) between the DOWN and GND pins');
    expect(said).not.toMatch(/\*\*|`/);
  });
});

describe('cable and hub advice', () => {
  const advice = (e: unknown, at: number, frame: Parameters<typeof failureAdvice>[2]) => {
    const s = { ...initial(), failure: explain(e, at, 'none') };
    const a = failureAdvice(s, 'mac', frame, englishKilnT, (x) => x);
    return [a.fix, a.notFoundSteps.step1, ...a.tips.flat()].join('\n');
  };
  const stops: [string, unknown, number][] = [
    ['a dropped cable', new DOMException('A transfer error has occurred.', 'NetworkError'), 2],
    ['two reads that differ', new Error('two reads of boot differ: USB is unreliable here.'), 2],
    ['nothing picked', new DOMException('No device selected.', 'NotFoundError'), 1],
  ];
  it.each(stops)('%s: never "not a hub" on a panel that needs a powered one, and still on one that doesn\'t', (_name, e, at) => {
    const own = advice(e, at, kilnFrame);
    expect(own).not.toMatch(/hub/);
    expect(own).toMatch(/USB (?:data cable or )?port/);
    expect(advice(e, at, s1Frame)).toMatch(/not a hub|instead of a hub|not through a hub/);
  });
});
