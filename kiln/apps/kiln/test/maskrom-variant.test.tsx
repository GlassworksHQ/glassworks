// @vitest-environment jsdom
// @vitest-environment-options { "url": "http://127.0.0.1:5174/dahua-vth5341g" }
// A panel that installs through its boot ROM: it leaves USB as the loader in its RAM starts, and its partition table may be
// another version's. The real session, flow, recipe and WebUSB code, with the panel on a simulated port (maskrom-port.ts).
import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { InstallFlow, LayoutMismatch, LoaderStopped, webRockUsbMaskrom, type RockUsbMaskromLoader } from '@glassworks/kiln-core';
import { FakeRockUsbDevice, buildGpt, type GptSpec } from '@glassworks/rockusb/fakes';
import { VTH_LAYOUT, vthRecipe } from '@glassworks/dahua-vth5341g-installer';
import { chipInfo } from '@glassworks/dahua-vth5341g-installer/fakes';
import { kilnFrame } from '@glassworks/dahua-vth5341g-installer/kiln';
import { LAYOUT as NS120 } from '@glassworks/sonoff-nspanel-pro-120-installer';
import { kilnText } from '../src/i18n/kiln';
import { detailLimit } from '../../../../gather/worker/public/install-stats.mjs';
import { reportFieldProblems } from '../src/report/handoff';
import { shareInstalls } from '../src/report/installs';
import { forgetTries } from '../src/report/tries';
import { explain } from '../src/wizard/explain';
import { Session, type SessionDeps } from '../src/wizard/session';
import { Wizard } from '../src/wizard/Wizard';
import { MaskromPort, type Stage } from './maskrom-port';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

const SAME = [['uboot', 8192], ['trust', 8192], ['misc', 8192], ['resource', 32768], ['kernel', 65536], ['boot', 65536], ['recovery', 131072], ['backup', 229376], ['security', 8192]] as const;
const table = (rest: readonly (readonly [string, number])[]): GptSpec[] => {
  let startLba = 0x4000;
  return [...SAME, ...rest].map(([name, sectors]) => { const at = startLba; startLba += sectors; return { name, startLba: at, sectors }; });
};
/** The table Kiln knows, and the one of a panel with 2020 firmware (research/hardware.md). */
const KNOWN = table([['cache', 131072], ['system', 2375680], ['metadata', 32768], ['vendor', 327680], ['oem', 65536], ['logo', 16384], ['dhstorage', 16384], ['frp', 1024], ['userdata', 11729887]]);
const larger = table([['cache', 786432], ['system', 3145728], ['metadata', 32768], ['vendor', 786432], ['oem', 262144], ['logo', 16384], ['dhstorage', 16384], ['frp', 1024], ['userdata', 9649119]]);

const counted: Record<string, unknown>[] = [];
const sessions: Session[] = [];
beforeEach(() => {
  counted.length = 0;
  localStorage.clear();
  sessionStorage.clear();
  forgetTries();
  shareInstalls(true);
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

function plugged(table: GptSpec[], stage: Stage = 'rom', options: ConstructorParameters<typeof MaskromPort>[2] = {}) {
  const disk = new FakeRockUsbDevice({ gpt: buildGpt(table), chipInfo: chipInfo('PX30'), bootCopyA: async () => ({ copy: 'copyA', unlocked: true }) });
  disk.unlocked = true;
  return new MaskromPort(disk, stage, options);
}
const turn = async (ms = 100) => { await new Promise((r) => { setImmediate(r); }); await vi.advanceTimersByTimeAsync(ms); };

function bench(table: GptSpec[], stage: Stage = 'rom', options: ConstructorParameters<typeof MaskromPort>[2] = {}) {
  const port = plugged(table, stage, options);
  let usbNow: () => object = () => port.usb;
  Object.defineProperty(navigator, 'usb', { configurable: true, get: () => usbNow() });
  const usb = webRockUsbMaskrom(VTH_LAYOUT);
  const reached = vi.fn(() => new Promise<string>(() => {})); // the install's own first step: far enough here
  const session = new Session({
    recipe: { ...vthRecipe(), checkLayout: reached } as unknown as SessionDeps['recipe'],
    frame: kilnFrame, simulated: true,
    devices: { knownFastboot: usb.knownInstaller, requestFastboot: usb.requestInstaller, knownAdb: async () => undefined, requestAdb: () => new Promise(() => {}) },
    requestFel: (before?: () => Promise<void>) => usb.requestLoader(before),
    asset: async () => new Uint8Array(5000), hasAsset: async () => false,
    backups: { save: async () => {}, files: async () => [], original: async () => undefined },
    loadKey: async () => ({ publicKey: 'QAAAAtest kiln@test' }), openTab: () => null, confirm: () => true, download: () => {},
  } as unknown as SessionDeps);
  sessions.push(session);
  const asks: string[] = [];
  const over = () => session.store.state.screen === 'error' || reached.mock.calls.length > 0;
  /** The Connect click, until the question `kind`, or without one also a click on each question, until the install begins or stops. */
  const connect = async (until?: string) => {
    session.store.dispatch({ type: 'go', screen: 'connect', flow: 'install' });
    void session.connectFel();
    return goOn(until);
  };
  const goOn = async (until?: string) => {
    for (let i = 0; i < 1000 && !over(); i++) {
      const { ask } = session.store.state;
      if (ask && ask.kind === until) break;
      if (ask && !ask.busy && !ask.error) { asks.push(ask.kind); void session.asks.click(); }
      await turn();
    }
    return { end: session.store.state.screen === 'error' ? 'stopped' : reached.mock.calls.length ? 'installing' : 'asking', asks };
  };
  return { session, port, usb, connect, goOn, show: () => render(<Wizard session={session} frame={kilnFrame} base="/dahua-vth5341g" />), browser: (now: () => object) => { usbNow = now; } };
}
const resets = (p: MaskromPort) => p.seen.filter((s) => s.includes('ResetDevice'));

describe('the panel reconnects as the loader in its RAM starts', () => {
  it('the person picks it again, with words that are true then, and Kiln goes on', async () => {
    const b = bench(KNOWN);
    expect((await b.connect('reconnect')).end).toBe('asking');
    b.show();
    const sheet = within(screen.getByRole('dialog'));
    expect(sheet.getByText('Your panel reconnected. Pick it again to go on.')).toBeTruthy();
    expect(screen.getByRole('dialog').textContent).toContain('In the list it’s called USB-MSC or similar.');
    expect(screen.getByRole('dialog').textContent).not.toMatch(/stock|restarted/);
    expect(await b.goOn()).toEqual({ end: 'installing', asks: ['reconnect', 'fastboot'] });
    expect(b.port.seen.filter((s) => s.startsWith('usbplug'))).toEqual(['usbplug TestUnitReady', 'usbplug ResetDevice']);
    expect(b.port.seen.filter((s) => /Write|Erase/.test(s))).toEqual([]);
    expect(counted).toEqual([]);
  });

  it('asks even where the browser remembers the panel. After the restart, the only one there needs no click', async () => {
    expect(await bench(KNOWN, 'rom', { remembers: true }).connect()).toEqual({ end: 'installing', asks: ['reconnect'] });
  });

  it('a panel that stays connected isn\'t asked about', async () => {
    expect(await bench(KNOWN, 'rom', { stays: true }).connect()).toEqual({ end: 'installing', asks: ['fastboot'] });
  });
});

describe('another panel is never taken for it', () => {
  it('one that shows up instead, in the same state, gets nothing', async () => {
    const b = bench(KNOWN);
    const other = plugged(KNOWN, 'usbplug');
    await b.connect('reconnect');
    b.port.unplug();
    b.port.others = [other.device];
    for (let i = 0; i < 300; i++) await turn();
    expect(b.session.store.state.ask?.kind).toBe('reconnect');
    expect(other.seen).toEqual([]);
  });

  it('one that waits in its stock Loader beside it isn\'t opened after the restart, first in the list or alone', async () => {
    const b = bench(KNOWN, 'rom', { remembers: true });
    const other = plugged(KNOWN, 'loader');
    const open = vi.spyOn(other.device, 'open');
    b.port.others = [other.device];
    expect((await b.connect('fastboot')).end).toBe('asking');
    expect(b.port.stage).toBe('loader');
    b.port.unplug(); // still restarting: only the other one is listed
    for (let i = 0; i < 100; i++) await turn();
    expect(b.session.store.state.ask?.kind).toBe('fastboot');
    expect(open).not.toHaveBeenCalled();
    expect(other.seen).toEqual([]);
    b.port.replug();
    expect((await b.goOn()).end).toBe('installing'); // the person's pick
    expect(other.seen).toEqual([]);
  });

  it('one that waits beside a panel in its Loader isn\'t taken when that one is unplugged', async () => {
    const b = bench(KNOWN, 'loader', { remembers: true });
    const other = plugged(KNOWN, 'loader');
    b.port.others = [other.device];
    b.port.device.close = async () => { b.port.unplug(); }; // right after its table was read and found to be right
    expect((await b.connect('fastboot')).end).toBe('asking');
    expect(b.port.seen).toContain('loader ReadLba');
    for (let i = 0; i < 50; i++) await turn();
    expect(other.seen).toEqual([]);
  });

  it('a pick whose connection opens too late for one try isn\'t taken by the next', async () => {
    const b = bench(KNOWN);
    const late = plugged(KNOWN, 'loader'), next = plugged(KNOWN, 'loader', { remembers: true });
    let picking: Promise<unknown> | undefined;
    let leave: (e: Error) => void = () => {};
    const first = await b.usb.requestLoader() as unknown as RockUsbMaskromLoader;
    const over = first.handoff(new Uint8Array(5000), new Uint8Array(5000), () => {}, (_kind, pick) => {
      picking = pick();
      return new Promise((_, reject) => { leave = reject; });
    }).catch((e: unknown) => e);
    let opens: () => void = () => {};
    const open = late.device.open.bind(late.device);
    late.device.open = async () => { await new Promise<void>((done) => { opens = done; }); late.device.open = open; return open(); };
    const close = vi.spyOn(late.device, 'close');
    b.browser(() => ({ ...b.port.usb, requestDevice: async () => late.device }));
    for (let i = 0; i < 30 && !picking; i++) await turn();
    await turn();
    leave(new Error('left'));
    expect(await over).toEqual(new Error('left'));
    b.browser(() => ({ ...next.usb, getDevices: async () => [late.device, next.device] }));
    await b.usb.requestLoader();
    opens();
    await picking?.catch(() => {});
    expect(close).toHaveBeenCalled();
    expect(await b.usb.knownInstaller()).toBeTruthy();
    expect(late.seen).toEqual([]);
    expect(next.seen).toContain('loader ReadLba');
  });

  it('once a picked panel was refused for its table, a look that was still going on lets its panel go', async () => {
    const b = bench(KNOWN, 'loader', { remembers: true });
    const wrong = plugged(larger, 'loader');
    let found: () => void = () => {};
    let looks = 0;
    await b.usb.requestLoader();
    const before = b.port.seen.length;
    b.browser(() => ({
      ...b.port.usb, requestDevice: async () => wrong.device,
      getDevices: async () => { looks++; await new Promise<void>((done) => { found = done; }); return [b.port.device]; },
    }));
    const flow = new InstallFlow({ ...vthRecipe(), fel: { ...vthRecipe().fel, reconnectAskAfterMs: 10 } } as never, {
      devices: { knownFastboot: b.usb.knownInstaller, requestFastboot: b.usb.requestInstaller },
    } as never, { log: () => {}, progress: () => {}, partition: () => {}, ask: (_kind: unknown, pick: () => unknown) => pick() } as never);
    const end = flow.connectFastboot().then(() => undefined, (e: unknown) => e);
    for (let i = 0; i < 20; i++) await turn(5);
    expect(await end).toBeInstanceOf(LayoutMismatch);
    expect(looks).toBe(1);
    found();
    for (let i = 0; i < 20; i++) await turn();
    expect(b.port.seen.slice(before)).toEqual([]);
  });

  it('with two in their Loader from the start, Kiln stays with the picked one', async () => {
    const b = bench(KNOWN, 'loader', { remembers: true });
    const other = plugged(KNOWN, 'loader');
    b.port.others = [other.device];
    expect(await b.connect()).toEqual({ end: 'installing', asks: [] });
    expect(other.seen).toEqual([]);
  });

  it('another partition table on one that Kiln looked at by itself doesn\'t end the install', async () => {
    const b = bench(KNOWN);
    await b.connect('reconnect');
    void b.session.asks.click();
    for (let i = 0; i < 20 && b.port.stage !== 'loader'; i++) await turn(5);
    const other = plugged(larger, 'loader');
    b.port.others = [other.device]; // plugged in meanwhile, and allowed before
    expect((await b.goOn('fastboot')).end).toBe('asking');
    expect(other.seen).toContain('loader ReadLba');
    expect((await b.goOn()).end).toBe('installing');
  });

  it('Kiln\'s own look and the person\'s pick never hold the panel both', async () => {
    const { port, usb } = bench(KNOWN, 'loader', { remembers: true });
    await usb.requestLoader();
    const close = vi.spyOn(port.device, 'close');
    const [known, picked] = await Promise.allSettled([usb.knownInstaller(), usb.requestInstaller()]);
    expect([known.status, picked.status]).toEqual(['fulfilled', 'rejected']);
    expect(close).not.toHaveBeenCalled();
  });
});

describe('the question can be left', () => {
  const list = { closed: async () => { throw new DOMException('No device selected.', 'NotFoundError'); } };
  it.each<[string, (b: ReturnType<typeof bench>) => void]>([
    ['Escape', () => { fireEvent.keyDown(screen.getByRole('dialog'), { key: 'Escape' }); }],
    ['Not now', () => { fireEvent.click(screen.getByRole('button', { name: 'Not now' })); }],
    ['the browser\'s list closed', (b) => { b.browser(() => ({ ...b.port.usb, requestDevice: list.closed })); fireEvent.click(screen.getByRole('button', { name: 'Pick the panel' })); }],
  ])('%s: the try ends like any other stop, and no restart is sent', async (_how, leave) => {
    const b = bench(KNOWN);
    await b.connect('reconnect');
    b.show();
    await act(async () => { leave(b); await turn(); await turn(); });
    expect(b.session.store.state).toMatchObject({ screen: 'error', ask: undefined });
    expect(screen.queryByRole('dialog')).toBeNull();
    const page = screen.getByRole('alert').textContent;
    expect(page).toContain('Unplug your panel, then start again');
    expect(page).toContain("Don't worry, nothing was written to your panel.");
    expect(page).toContain("Unplug your panel's power, start it in recovery mode again, then try again.");
    expect(screen.getByRole('list', { name: 'Recovery mode steps' }).textContent).toContain('Bridge TP1 and TP2');
    expect(counted).toEqual([expect.objectContaining({ result: 'abandoned', reason: 'usbNotPicked', phase: 'boot' })]);
    await act(async () => { for (let i = 0; i < 50; i++) await turn(); });
    expect(resets(b.port)).toEqual([]);
  });

  it.each<[string, (b: ReturnType<typeof bench>) => void]>([
    ['it was left', (b) => { b.session.asks.decline(); }], ['the page closed', (b) => { b.session.close(); }],
  ])('a panel picked after %s isn\'t opened, and gets no command', async (_when, end) => {
    const b = bench(KNOWN);
    await b.connect('reconnect');
    let pick: (d: USBDevice) => void = () => {};
    b.browser(() => ({ ...b.port.usb, requestDevice: () => new Promise<USBDevice>((done) => { pick = done; }) }));
    void b.session.asks.click();
    await turn();
    const open = vi.spyOn(b.port.device, 'open');
    const before = b.port.seen.length;
    end(b);
    await turn();
    pick(b.port.device);
    for (let i = 0; i < 50; i++) await turn();
    expect(open).not.toHaveBeenCalled();
    expect(b.port.seen.slice(before)).toEqual([]);
  });

  it('after a step before it changed the panel, the page doesn\'t say that nothing was written', async () => {
    const e = new LoaderStopped('notPicked', 'x');
    expect(explain(e, 3, 'none', false, 'apps', 2).happened).not.toBe(explain(e, 2, 'none').happened);
  });
});

describe('the boot ROM doesn\'t answer', () => {
  it('a loader that already runs in RAM is unknown: it gets no other command, and the panel needs its power off', async () => {
    const b = bench(KNOWN, 'usbplug');
    expect(await b.connect()).toEqual({ end: 'stopped', asks: [] });
    expect(b.port.seen).toEqual(['usbplug 0x471']);
    b.show();
    expect(screen.getByRole('alert').textContent).toContain("Unplug your panel's power, start it in recovery mode again, then try again.");
    expect(counted).toEqual([expect.objectContaining({ result: 'failure', reason: 'loaderRefused', detail: expect.stringContaining('0x471') })]);
  });

  it('a panel picked again that is in its own Loader isn\'t the one that was asked for', async () => {
    const b = bench(KNOWN);
    await b.connect('reconnect');
    const other = plugged(KNOWN, 'loader');
    b.browser(() => ({ ...b.port.usb, requestDevice: async () => other.device }));
    expect((await b.goOn()).end).toBe('stopped');
    expect(other.seen).toEqual([]);
  });
});

describe('a panel with another partition table', () => {
  it.each<[string, Stage, string]>([['right after it was picked', 'loader', 'read'], ['after the restart into its Loader', 'rom', 'return']])('%s: stops, and the count says which table', async (_when, stage, step) => {
    const b = bench(larger, stage);
    expect((await b.connect()).end).toBe('stopped');
    expect(b.session.store.state.ask).toBeFalsy();
    expect(counted).toHaveLength(1);
    expect(counted[0]).toMatchObject({ frame: 'dahua-vth5341g', result: 'failure', phase: 'boot', step, reason: 'layout', last: 'connected' });
    const detail = String(counted[0]!.detail);
    expect(detail).toContain('cache is at LBA 0x8c000, 786432 sectors, not 0x8c000, 131072.');
    expect(detail).toContain('Chip PX30');
    expect(detail).toContain('cache+c0000 system+300000');
    expect(detail).toMatch(/dhstorage\+4000 frp\+400 userdata\+933bdf · (?:open · )?USB 2207:330d bcdUSB 0x0201$/);
  });

  it('says what to do, offers the report with the table in it, and no second try', async () => {
    const b = bench(larger, 'loader');
    await b.connect();
    render(<Wizard session={b.session} frame={kilnFrame} base="/dahua-vth5341g" />);
    const card = within(screen.getByRole('alert'));
    expect(card.getByRole('heading', { level: 1 }).textContent).toBe("Kiln doesn't support this version of your panel yet");
    expect(card.getByRole('status').textContent).toMatch(/^Nothing was written to your panel\. To use it as before, unplug/);
    expect(card.queryByRole('button', { name: 'Try again' })).toBeNull();
    fireEvent.click(card.getAllByRole('button', { name: 'Report a problem' })[0]!);
    // in a part of its own that nobody can change, and the person's own field is empty
    const sheet = within(screen.getByRole('dialog'));
    const found = sheet.getByRole('region', { name: 'What Kiln found' }).textContent;
    expect(found.split('\n')).toHaveLength(1 + KNOWN.length);
    expect(found).toContain('Chip PX30.');
    expect(found).toContain('cache 0x8c000 786432 (384 MiB)');
    expect(reportFieldProblems(found)).toEqual({});
    for (const field of sheet.getAllByRole<HTMLTextAreaElement>('textbox')) expect(field.value).toBe('');
    // sent as it is, with nothing typed
    fireEvent.click(sheet.getByRole('button', { name: 'Preview' }));
    expect(document.querySelector('.report-parts')!.textContent).toContain(found);
  });
});

describe('the table in an error', () => {
  const partitions = (all: GptSpec[]) => all.map((p) => ({ ...p, endLba: p.startLba + p.sectors - 1, bytes: p.sectors * 512 }));

  it('fits in the count for the longest table we know', () => {
    const all = Object.entries(NS120.parts).map(([name, p]) => ({ name, startLba: p.startLba, sectors: p.sectors }));
    const { message } = new LayoutMismatch('userdata is at LBA 0x79c800, 7288768 sectors, not 0x79c800, at least 4000000. This isn\'t the layout Kiln expects', '3326', partitions(all));
    expect(message.length + ' · USB 2207:330d bcdUSB 0x0201'.length + 'LayoutMismatch: '.length).toBeLessThan(detailLimit);
  });

  it('names only what Kiln knows, and numbers every other partition', () => {
    const e = new LayoutMismatch('x', '', partitions([
      { name: 'boot', startLba: 1, sectors: 2 }, { name: 'unit-7F3K9', startLba: 3, sectors: 1 }, { name: '', startLba: 9, sectors: 1 }, { name: 'userdata', startLba: 10, sectors: 4 },
    ]));
    expect(e.message).toBe('x; nothing was changed. Chip unknown, partitions in hex sectors: 1 boot+2 other1+1 9 other2+1 userdata+4');
    expect(e.table).toContain('\nother1 0x3 1 (0 MiB)\nother2 0x9 1 (0 MiB)\n');
    expect(JSON.stringify(Object.entries(e)) + e.message).not.toContain('7F3K9');
  });

  it('the frame knows the name of every partition on its panels', () => {
    const own = [...Object.keys(VTH_LAYOUT.parts), ...VTH_LAYOUT.names ?? []];
    for (const all of [KNOWN, larger]) expect(new LayoutMismatch('x', '', partitions(all), own).table).not.toContain('other');
  });

  it('once something was written, the way back is Undo as before', () => {
    const e = new LayoutMismatch('x', 'PX30', []);
    for (const f of [explain(e, 2, 'maybe'), explain(e, 2, 'none', false, 'written'), explain(e, 3, 'none', true)]) expect(f.partitions).toBeUndefined();
    expect(explain(e, 2, 'none').title).toBe(kilnText('explain.layout.title'));
  });
});
