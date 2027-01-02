// @vitest-environment jsdom
// @vitest-environment-options { "url": "http://127.0.0.1:5174/dahua-vth5341g" }
// A panel that installs through its boot ROM: it leaves USB as the loader in its RAM starts, and its partition table may be
// another version's. The real session, flow, recipe and WebUSB code, with the panel on a simulated port (maskrom-port.ts).
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { LayoutMismatch, webRockUsbMaskrom } from '@glassworks/kiln-core';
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

/** The whole table of the panel Kiln knows (research/hardware.md), and the same one with a larger cache. */
const KNOWN: GptSpec[] = ([
  ['uboot', 8192], ['trust', 8192], ['misc', 8192], ['resource', 32768], ['kernel', 65536], ['boot', 65536], ['recovery', 131072], ['backup', 229376], ['security', 8192],
  ['cache', 131072], ['system', 2375680], ['metadata', 32768], ['vendor', 327680], ['oem', 65536], ['logo', 16384], ['dhstorage', 16384], ['frp', 1024], ['userdata', 11729887],
] as [string, number][]).reduce<GptSpec[]>((all, [name, sectors]) => {
  const last = all.at(-1);
  return [...all, { name, startLba: last ? last.startLba + last.sectors : 0x4000, sectors }];
}, []);
const larger = (() => {
  let moved = 0;
  return KNOWN.map((p) => {
    const at = { ...p, startLba: p.startLba + moved, sectors: p.name === 'cache' ? 786432 : p.sectors };
    moved += at.sectors - p.sectors;
    return at;
  });
})();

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

function bench(table: GptSpec[], stage: Stage = 'rom', options: ConstructorParameters<typeof MaskromPort>[2] = {}) {
  const disk = new FakeRockUsbDevice({ gpt: buildGpt(table), chipInfo: chipInfo('PX30'), bootCopyA: async () => ({ copy: 'copyA', unlocked: true }) });
  disk.unlocked = true;
  const port = new MaskromPort(disk, stage, options);
  Object.defineProperty(navigator, 'usb', { configurable: true, get: () => port.usb });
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
  let asks = 0;
  /** The Connect click, and a click on each question that follows, until the install begins or stops. */
  const connect = async () => {
    session.store.dispatch({ type: 'go', screen: 'connect', flow: 'install' });
    asks = 0;
    void session.connectFel();
    for (let i = 0; i < 2000 && session.store.state.screen !== 'error' && !reached.mock.calls.length; i++) {
      const { ask } = session.store.state;
      if (ask && !ask.busy && !ask.error) { asks++; void session.asks.click(); }
      await new Promise((r) => { setImmediate(r); });
      await vi.advanceTimersByTimeAsync(100);
    }
    return { end: session.store.state.screen === 'error' ? 'stopped' : reached.mock.calls.length ? 'installing' : 'stuck', asks };
  };
  return { session, port, connect };
}

describe('the panel leaves USB as the loader in its RAM starts', () => {
  it('Kiln opens it again and goes on, with a click for each new connection', async () => {
    const b = bench(KNOWN);
    expect(await b.connect()).toEqual({ end: 'installing', asks: 2 });
    expect(b.port.seen.filter((s) => s.startsWith('usbplug'))).toEqual(['usbplug TestUnitReady', 'usbplug ResetDevice']);
    expect(counted).toEqual([]);
  });

  it('without a click where the browser remembers the panel', async () => {
    const b = bench(KNOWN, 'rom', { remembers: true });
    expect(await b.connect()).toEqual({ end: 'installing', asks: 0 });
  });

  it('never opens another panel by itself that waited beside it', async () => {
    const b = bench(KNOWN);
    const other = new MaskromPort(new FakeRockUsbDevice({ gpt: buildGpt(KNOWN), chipInfo: chipInfo('PX30') }));
    const open = vi.spyOn(other.device, 'open');
    b.port.others = [other.device];
    b.session.store.dispatch({ type: 'go', screen: 'connect', flow: 'install' });
    void b.session.connectFel();
    for (let i = 0; i < 300 && !b.session.store.state.ask; i++) { await new Promise((r) => { setImmediate(r); }); await vi.advanceTimersByTimeAsync(50); }
    expect(b.session.store.state.ask?.kind).toBe('fastboot'); // the person picks
    expect(b.port.stage).toBe('usbplug');
    expect(open).not.toHaveBeenCalled();
    expect(other.seen).toEqual([]);
  });

  it('a panel that stays connected goes on as before', async () => {
    const b = bench(KNOWN, 'rom', { stays: true });
    expect(await b.connect()).toEqual({ end: 'installing', asks: 1 });
    expect(b.port.uploads).toBeGreaterThan(0);
  });

  it('a try that finds that loader running already doesn\'t send it again', async () => {
    const b = bench(KNOWN, 'usbplug');
    expect(await b.connect()).toEqual({ end: 'installing', asks: 1 });
    expect(b.port.uploads).toBe(0);
    expect(b.port.seen.slice(0, 3)).toEqual(['usbplug 0x471', 'usbplug TestUnitReady', 'usbplug TestUnitReady']);
  });

  it('never writes to the panel on the way', async () => {
    const b = bench(KNOWN);
    await b.connect();
    expect(b.port.seen.filter((s) => /Write|Erase/.test(s))).toEqual([]);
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
    expect(detail).toContain('cache+c0000 system+244000');
    expect(detail).toMatch(/dhstorage\+4000 frp\+400 userdata\+b2fbdf · (?:open · )?USB 2207:330d bcdUSB 0x0201$/);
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
    const note = within(screen.getByRole('dialog')).getAllByRole<HTMLTextAreaElement>('textbox').find((x) => x.value.includes('Partitions'))!.value;
    expect(note.split('\n')).toHaveLength(1 + KNOWN.length);
    expect(note).toContain('Chip PX30.');
    expect(note).toContain('cache 0x8c000 786432 (384 MiB)');
    expect(reportFieldProblems(note)).toEqual({});
  });
});

describe('the table in an error', () => {
  const partitions = (all: GptSpec[]) => all.map((p) => ({ ...p, endLba: p.startLba + p.sectors - 1, bytes: p.sectors * 512 }));

  it('fits in the count for the longest table we know', () => {
    const all = Object.entries(NS120.parts).map(([name, p]) => ({ name, startLba: p.startLba, sectors: p.sectors }));
    const { message } = new LayoutMismatch('userdata is at LBA 0x79c800, 7288768 sectors, not 0x79c800, at least 4000000. This isn\'t the layout Kiln expects', '3326', partitions(all));
    expect(message.length + ' · USB 2207:330d bcdUSB 0x0201'.length + 'LayoutMismatch: '.length).toBeLessThan(detailLimit);
  });

  it('keeps names short and plain, whatever the panel says', () => {
    const e = new LayoutMismatch('x', '', partitions([{ name: 'a\n<b>@c.d' + 'e'.repeat(40), startLba: 1, sectors: 2 }, { name: '', startLba: 9, sectors: 1 }]));
    expect(e.message).toBe('x; nothing was changed. Chip unknown, partitions in hex sectors: 1 abc.deeeeeeeeeeeeeee+2 9 unnamed+1');
  });

  it('once something was written, the way back is Undo as before', () => {
    const e = new LayoutMismatch('x', 'PX30', []);
    for (const f of [explain(e, 2, 'maybe'), explain(e, 2, 'none', false, 'written'), explain(e, 3, 'none', true)]) expect(f.partitions).toBeUndefined();
    expect(explain(e, 2, 'none').title).toBe(kilnText('explain.layout.title'));
  });
});
