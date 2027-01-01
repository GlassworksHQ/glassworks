// @vitest-environment jsdom
// Undo compares the kernel in the backup with the one the panel runs, before it removes Glassworks (#5146). Real S1 recipe,
// simulated panel and browser storage. Which panels have the switch (`backup.kernelLine`) is at the end, with one without it.
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import { RadioStop } from '@glassworks/app-adb';
import { s1Plus } from '@glassworks/aqara-s1-plus-installer';
import { bootKernelLine } from '@glassworks/bootpatch';
import { Fastboot } from '@glassworks/fastboot';
import { FelDevice } from '@glassworks/fel';
import { FakeBrom, FakeUboot, makeSpl } from '@glassworks/fel/fakes';
import { KILN } from '@glassworks/frames/kiln';
import { BackupStore, BootMismatchError, backupFile, backupZip, type BackupMeta } from '@glassworks/kiln-core';
import { installFakeIdb } from '../../../packages/kiln-core/test/fakeIdb';
import { UndoMeasurement } from '../src/report/undo';
import { demoBootImage } from '../src/wizard/demo';
import { registry } from '../src/wizard/registry';
import { Session } from '../src/wizard/session';
import { initial } from '../src/wizard/state';
import { Wizard } from '../src/wizard/Wizard';
import { frame as s1PlusUi } from './s1-frame';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});
let idb: { restore: () => void } | undefined;
afterEach(() => { cleanup(); registry.clear(); localStorage.clear(); idb?.restore(); idb = undefined; vi.restoreAllMocks(); });
vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

const RELEASE = '4.9.170';
const A = '#1 SMP PREEMPT Tue Dec 2 14:22:03 CST 2025';
const B = '#2 SMP PREEMPT Mon Mar 9 10:11:12 CST 2026';

/** A boot image whose kernel says it is `build`; without one, its kernel says nothing (a compressed one, say). */
function boot(build?: string): Uint8Array {
  const b = demoBootImage(64 << 10);
  const dv = new DataView(b.buffer);
  const ramdisk = b.slice(4096, 4096 + dv.getUint32(16, true));
  dv.setUint32(8, 1024, true);
  b.fill(0, 4096, 8192);
  b.fill(0x77, 4096, 4096 + 1024);
  if (build) b.set(new TextEncoder().encode(`Linux version ${RELEASE} (builder@maker) (gcc 7.4) ${build}\n\0`), 4096 + 100);
  b.set(ramdisk, 8192);
  return b;
}

interface Saved { day: string; build?: string; firmware?: string }
interface Setup {
  saved: Saved[]; runs?: string; version?: string; on?: boolean; giveBackFails?: Error;
  /** The panel in recovery mode. */
  uboot?: FakeUboot;
  /** What the next device lists do instead of giving the panel. */
  picks?: (() => Promise<never>)[];
  patched?: { now: boolean };
  depth?: 'keep' | 'factory';
}

async function open({ saved, runs, version, on = true, giveBackFails, uboot, picks = [], patched, depth = 'keep' }: Setup) {
  idb = installFakeIdb();
  const store = new BackupStore('undo-kernel');
  const metas: BackupMeta[] = [];
  for (const { day, build, firmware } of saved) {
    const parts = { boot: boot(build), vbmeta: new Uint8Array(4096).fill(Number(day.slice(-2))), bootloader: new Uint8Array(4096).fill(0x5a) };
    const files = await Promise.all(Object.entries(parts).map(([p, d]) => backupFile(p, d)));
    const meta: BackupMeta = {
      id: `s1-backup-${day.replaceAll('-', '')}-120000`, created: `${day}T12:00:00Z`, bootWasPatched: false, ...(firmware ? { firmware } : {}),
      files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
    };
    await store.save(meta, files);
    metas.push(meta);
  }
  const sent: string[] = [];
  const panel = {
    run: vi.fn(async (cmd: string) => {
      sent.push(cmd);
      const out = cmd === 'uname -r' ? runs && RELEASE : cmd === 'uname -v' ? runs : cmd === 'getprop ro.build.display.id' ? version : '';
      return { out: out ? `${out}\n` : '', code: 0 };
    }),
    push: vi.fn(async () => {}), close: vi.fn(async () => {}),
  };
  const giveBack = vi.fn(async () => { if (giveBackFails) throw giveBackFails; return { app: 'removed' as const, note: 'Glassworks is removed.' }; });
  const recipe = { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => patched?.now ?? false, kernelLine: on ? bootKernelLine : undefined } };
  const frame = { ...s1PlusUi, recipe, giveBack };
  const fastboot = async () => uboot ? new Fastboot(uboot) : new Promise<never>(() => {});
  const s = new Session({
    recipe, frame, requestFel: async () => uboot ? new FelDevice(new FakeBrom()) : new Promise<never>(() => {}),
    asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)), hasAsset: async () => Boolean(uboot), backups: store,
    sleep: () => new Promise((r) => setTimeout(r, 0)),
    loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
    devices: { knownFastboot: async () => uboot && new Fastboot(uboot), requestFastboot: fastboot, knownAdb: async () => undefined, requestAdb: async () => picks.shift()?.() ?? panel },
  }, initial('undo'));
  render(<Wizard session={s} frame={frame} base="/aqara-s1-plus" />);
  await act(() => s.openUndo(depth));
  await vi.waitFor(() => expect(s.store.state.undo.ready).toBe(true));
  const remove = async (id?: string) => {
    if (id) await act(() => s.undoSelectBrowser(id));
    await act(() => s.undoContinue());
    await act(() => s.undoRemove());
  };
  return { s, metas, sent, giveBack, remove };
}
const button = (name: string) => screen.queryByRole('button', { name });
const DIFFERENT = 'This backup is from a different firmware version';
const ASK = "Continue if this backup is from this panel's last install. Kiln checks it again before it writes anything.";

describe('a normal Undo shows nothing new', () => {
  it.each([
    ['the same version and kernel', { saved: [{ day: '2026-12-01', build: A, firmware: '4.5' }], runs: A, version: '4.5' }],
    ['the same version, and a kernel that says nothing', { saved: [{ day: '2026-12-01', firmware: '4.5' }], runs: A, version: '4.5' }],
    ['the same version, and a panel that says nothing of its kernel', { saved: [{ day: '2026-12-01', build: A, firmware: '4.5' }], version: '4.5' }],
    ['an old backup without a version, with the same kernel', { saved: [{ day: '2026-12-01', build: A }], runs: A, version: '4.5' }],
  ] satisfies [string, Setup][])('%s', async (_, setup) => {
    const { s, giveBack, remove } = await open(setup);
    await remove();
    expect(giveBack).toHaveBeenCalledTimes(1);
    expect(s.store.state.screen).toBe('connect');
    expect(s.store.state.undo.firmwareMismatch).toBeUndefined();
    s.close();
  });
});

describe('another kernel stops Undo before Glassworks is removed', () => {
  it.each([['an old backup without a version', undefined], ['a backup with the same version', '4.5']])('%s', async (_, firmware) => {
    const { s, giveBack, remove } = await open({ saved: [{ day: '2026-12-01', build: A, firmware }], runs: B, version: '4.5' });
    await remove();
    expect(giveBack).not.toHaveBeenCalled();
    expect(s.store.state.changed).toBeFalsy();
    expect(screen.getByText(DIFFERENT)).toBeTruthy();
    expect(screen.getByText(/Choose the backup from when you last installed Glassworks on this panel, or its ZIP/)).toBeTruthy();
    expect(button('Use matching backup')).toBeNull();
    expect(button('Choose another backup')).toBeTruthy();
    s.close();
  });

  it('offers the newest saved backup that fits, by its date, and goes on with it', async () => {
    const { s, metas, giveBack, remove } = await open({
      saved: [{ day: '2026-11-01', build: B }, { day: '2026-11-20', build: B }, { day: '2026-12-01', build: A }], runs: B, version: '4.6',
    });
    await remove(); // the newest, from another panel of the same model
    expect(s.store.state.undo.firmwareMismatch).toEqual({ kernel: true, matchingId: metas[1]!.id });
    const date = new Intl.DateTimeFormat('en', { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(metas[1]!.created));
    expect(document.body.textContent?.replace(/\s/g, ' ')).toContain(`Use your backup from ${date}. It fits your panel.`.replace(/\s/g, ' '));
    fireEvent.click(button('Use matching backup')!);
    await vi.waitFor(() => expect(s.store.state.undo.selectedId).toBe(metas[1]!.id));
    await vi.waitFor(() => expect(s.store.state.undo.firmwareMismatch).toBeUndefined());
    await act(() => s.undoRemove());
    expect(giveBack).toHaveBeenCalledTimes(1);
    s.close();
  });

  it("doesn't offer a backup of the panel's version whose kernel is another one, nor one that says nothing", async () => {
    const { s, remove } = await open({
      saved: [{ day: '2026-11-01' }, { day: '2026-11-20', build: A, firmware: '4.6' }, { day: '2026-12-01', build: A, firmware: '4.5' }], runs: B, version: '4.6',
    });
    await remove();
    expect(s.store.state.undo.firmwareMismatch).toEqual({ panel: '4.6', backup: '4.5' });
    s.close();
  });

  it('checks a ZIP without a version too', async () => {
    const { s, metas, giveBack, remove } = await open({ saved: [{ day: '2026-12-01', build: B }], runs: B, version: '4.6' });
    const files = await Promise.all(Object.entries({ boot: boot(A), vbmeta: new Uint8Array(4096), bootloader: new Uint8Array(4096) }).map(([p, d]) => backupFile(p, d)));
    const blob = backupZip({ ...metas[0]!, id: 's1-backup-20261015-120000', files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })) }, files);
    const bytes = await new Promise<ArrayBuffer>((ok) => { const r = new FileReader(); r.onload = () => ok(r.result as ArrayBuffer); r.readAsArrayBuffer(blob); });
    await act(() => s.undoFromFile(Object.assign(new File([bytes], 'b.zip'), { arrayBuffer: async () => bytes })));
    await vi.waitFor(() => expect(s.store.state.undo.source).toBe('file'));
    await remove();
    expect(giveBack).not.toHaveBeenCalled();
    expect(s.store.state.undo.firmwareMismatch).toEqual({ kernel: true, matchingId: metas[0]!.id });
    s.close();
  });

  it('"Use this one anyway" goes on to recovery mode, which compares the whole boot image and writes nothing', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    const uboot = new FakeUboot([['boot', boot(B)], ['vbmeta', new Uint8Array(4096)], ['bootloader', new Uint8Array(4096)], ['misc', new Uint8Array(4096)], ['super', 0x60000000]]);
    const { s, giveBack, remove } = await open({ saved: [{ day: '2026-12-01', build: A }], runs: B, uboot });
    await remove();
    fireEvent.click(button('Use this one anyway…')!);
    await act(async () => { fireEvent.click(button('Use this one anyway')!); });
    await vi.waitFor(() => expect(s.store.state.screen).toBe('connect'));
    expect(giveBack).toHaveBeenCalledTimes(1);
    const stop = vi.spyOn(UndoMeasurement.prototype, 'fail');
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('error');
    expect(s.store.state.failure?.bootCheckStop).toMatchObject({ kind: 'mismatch', diffs: ['kernel'] });
    expect(stop.mock.calls.map(([e]) => e).some((e) => e instanceof BootMismatchError)).toBe(true);
    expect(uboot.flashed).toEqual([]);
    s.close();
  });

  it.each([
    ['a closed device list', 'No panel was picked. Make sure your panel is on and plugged into this computer, then try again. Nothing was changed.'],
    ['a backup that can\'t be restored', /already modified|earlier install|missing/],
  ] as const)('after the offer, %s shows its own reason, not the offer again', async (what, reason) => {
    const picks: (() => Promise<never>)[] = [];
    const patched = { now: false };
    const { s, remove } = await open({ saved: [{ day: '2026-11-20', build: B }, { day: '2026-12-01', build: A }], runs: B, picks, patched });
    await remove();
    expect(screen.getByText(/^Use your backup from /)).toBeTruthy();
    if (what === 'a closed device list') picks.push(async () => { throw new DOMException('No device selected.', 'NotFoundError'); });
    else patched.now = true;
    fireEvent.click(button('Use this one anyway…')!);
    await act(async () => { fireEvent.click(button('Use this one anyway')!); });
    await vi.waitFor(() => expect(s.store.state.undo.note?.kind).toBe('err'));
    expect(screen.queryByText(/^Use your backup from /)).toBeNull();
    expect(screen.getByText(reason)).toBeTruthy();
    expect(button('Use matching backup')).toBeTruthy(); // still the way on
    s.close();
  });
});

describe("when nothing says whether it fits", () => {
  it.each([['the backup', { saved: [{ day: '2026-12-01' }], runs: A, version: '4.5' }], ['the panel', { saved: [{ day: '2026-12-01', build: A }], version: '4.5' }]] satisfies [string, Setup][],
  )('asks first (%s has no kernel to read), then goes on', async (_, setup) => {
    const { s, giveBack, remove } = await open(setup);
    await remove();
    expect(giveBack).not.toHaveBeenCalled();
    expect(s.store.state.changed).toBeFalsy();
    expect(screen.getByText(ASK)).toBeTruthy();
    expect(button('Choose another backup')).toBeTruthy();
    expect(button('Use this one anyway…')).toBeNull();
    await act(async () => { fireEvent.click(button('Continue')!); });
    await vi.waitFor(() => expect(giveBack).toHaveBeenCalledTimes(1));
    s.close();
  });

  it('"Choose another backup" goes back to the list', async () => {
    const { s, remove } = await open({ saved: [{ day: '2026-12-01' }], runs: A });
    await remove();
    await act(async () => { fireEvent.click(button('Choose another backup')!); });
    await vi.waitFor(() => expect(s.store.state.screen).toBe('undo'));
    expect(s.store.state.undo.firmwareMismatch).toBeUndefined();
    s.close();
  });
});

it('the kernel stays out of the log, the report, the stats, the browser and the page, and the hostname is never asked for', async () => {
  const fail = vi.spyOn(UndoMeasurement.prototype, 'fail');
  const { s, sent, remove } = await open({ saved: [{ day: '2026-12-01', build: A }], runs: B });
  await remove();
  expect(sent.filter((c) => c.includes('uname'))).toEqual(['uname -r', 'uname -v']);
  // the log and every report are made from the state and from what the stats were given
  expect(fail).toHaveBeenCalledTimes(1);
  const seen = JSON.stringify([s.store.state, fail.mock.calls.map(([e, c]) => [String(e), { ...c, connection: undefined }]), { ...localStorage }])
    + document.body.textContent;
  for (const secret of [RELEASE, 'SMP PREEMPT', 'builder@maker']) expect(seen).not.toContain(secret);
  s.close();
});

/** Their `uname` was compared with backups of theirs on real panels. */
const CHECKED = ['aqara-s1-plus', 'shelly-wall-display-xl', 'sonoff-nspanel-pro-120'];

describe.each(CHECKED)('%s, with its own recipe and backup', (id) => {
  async function own(build: string, runs: string) {
    const entry = await KILN[id as keyof typeof KILN]?.();
    if (entry?.kind !== 'wizard') throw new Error(id);
    const plan = entry.frame.recipe.backup;
    const image = boot(build);
    if (id === 'sonoff-nspanel-pro-120') new DataView(image.buffer).setUint32(40, 0, true); // its boot has a v0 header
    idb = installFakeIdb();
    const store = new BackupStore(plan.db);
    const files = await Promise.all(plan.parts.map((part) => backupFile(part, part === 'boot' ? image : new Uint8Array(4096).fill(0x5a))));
    await store.save({
      id: `${plan.idPrefix}-20261201-120000`, created: '2026-12-01T12:00:00Z', bootWasPatched: false,
      files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
    }, files);
    const panel = { run: async (cmd: string) => ({ out: cmd === 'uname -r' ? RELEASE : cmd === 'uname -v' ? runs : '', code: 0 }), push: async () => {}, close: async () => {} };
    const giveBack = vi.fn(async () => ({ app: 'removed' as const, note: 'Glassworks is removed.' }));
    // only what needs the WASM is stubbed: the reader of the kernel line is the recipe's own
    const recipe = { ...entry.frame.recipe, backup: { ...plan, isPatched: async () => false } };
    const frame = { ...entry.frame, recipe, giveBack };
    const s = new Session({
      recipe, frame, requestFel: () => new Promise(() => {}), asset: async () => new Uint8Array(0), hasAsset: async () => false, backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      devices: { knownFastboot: async () => undefined, requestFastboot: () => new Promise(() => {}), knownAdb: async () => undefined, requestAdb: async () => panel },
    }, initial('undo'));
    render(<Wizard session={s} frame={frame} base={`/${id}`} />);
    await act(() => s.openUndo('keep'));
    await vi.waitFor(() => expect(s.store.state.undo.ready).toBe(true));
    await act(() => s.undoContinue());
    await act(() => s.undoRemove());
    return { s, giveBack };
  }

  it('an old backup with the same kernel goes on without a word', async () => {
    const { s, giveBack } = await own(A, A);
    expect(giveBack).toHaveBeenCalledTimes(1);
    expect(s.store.state.undo.firmwareMismatch).toBeUndefined();
    s.close();
  });

  it('one with another kernel stops before Glassworks is removed', async () => {
    const { s, giveBack } = await own(A, B);
    expect(giveBack).not.toHaveBeenCalled();
    expect(s.store.state.undo.firmwareMismatch).toEqual({ kernel: true });
    expect(screen.getByText(DIFFERENT)).toBeTruthy();
    s.close();
  });
});

describe('a panel without the switch', () => {
  it('asks no kernel and shows nothing new: a backup without a version goes on to recovery mode, as before', async () => {
    const { s, sent, giveBack, remove } = await open({ saved: [{ day: '2026-12-01', build: A }], runs: B, version: '4.5', on: false });
    await remove();
    expect(sent).toEqual([]);
    expect(giveBack).toHaveBeenCalledTimes(1);
    expect(s.store.state.screen).toBe('connect');
    s.close();
  });

  it('compares versions only, and offers a backup by its version only', async () => {
    const { s, metas, sent, remove } = await open({
      saved: [{ day: '2026-11-02', build: A, firmware: '4.6' }, { day: '2026-11-20', build: B }, { day: '2026-12-01', build: A, firmware: '4.5' }], runs: B, version: '4.6', on: false,
    });
    await remove();
    expect(sent.some((c) => c.includes('uname'))).toBe(false);
    expect(s.store.state.undo.firmwareMismatch).toEqual({ panel: '4.6', backup: '4.5', matchingId: metas[0]!.id });
    s.close();
  });

  it('is every one whose own kernel, by `uname`, nobody saw match a backup of it: add its id here with the switch', async () => {
    const wizards = (await Promise.all(Object.values(KILN).map((load) => load()))).flatMap((e) => e.kind === 'wizard' ? [e.frame] : []);
    expect(wizards.length).toBeGreaterThanOrEqual(7);
    expect(wizards.filter((f) => f.recipe.backup.kernelLine).map((f) => f.id).sort()).toEqual(CHECKED);
  });
});

describe('a radio that is not back on its original firmware', () => {
  const normal: Setup = { saved: [{ day: '2026-12-01', build: A, firmware: '4.5' }], runs: A, version: '4.5' };
  const TEXTS = {
    restart: ['Your panel needs a restart', 'Restart your panel, then try Undo again. Glassworks is still installed, and Undo checks the radio again first.'],
    noImage: ['The panel has no copy of its original radio firmware', 'Use a factory reset to go on. It brings the original software back and erases your panel’s settings, but the radio keeps its current firmware.'],
    flash: ['The radio needs its original firmware first', 'In Home Assistant, choose the original image under “Radio firmware image” and press “Flash radio firmware”. Then try Undo again.'],
    booting: ['Your panel is still starting', 'Leave your panel on and plugged in until it has finished starting, then try Undo again.'],
    wait: ['Leave your panel on', 'Leave your panel on and plugged in, then try Undo again in a few minutes. Glassworks may still be putting the original radio firmware back.'],
    reinstall: ["Glassworks isn't running on your panel", 'Install Glassworks again, then try Undo again. Kiln needs it running to put the original radio firmware back.'],
  } as const;
  const advices = Object.keys(TEXTS) as (keyof typeof TEXTS)[];

  it.each(advices)('keeping the settings: %s', async (advice) => {
    const { s, remove } = await open({ ...normal, giveBackFails: new RadioStop(advice, 'seen on the panel') });
    await remove();
    for (const text of TEXTS[advice]) expect(screen.getByText(text)).toBeTruthy();
    expect(screen.queryByText(/cable|plugged into this computer/)).toBeNull();
    expect(button('Try again')).toBeTruthy();
    s.close();
  });

  it.each(advices)("before a factory reset: %s goes on to recovery mode only when nothing can be writing", async (advice) => {
    const stop = new RadioStop(advice, 'seen on the panel');
    const { s, remove } = await open({ ...normal, depth: 'factory', giveBackFails: stop });
    await remove();
    if (stop.mayWrite) {
      expect(['wait', 'booting']).toContain(advice);
      for (const text of TEXTS[advice]) expect(screen.getByText(text)).toBeTruthy();
      expect(s.store.state.undo.tried).toBe(false);
      await act(() => s.undoContinue()); // tries the radio again
      expect(s.store.state.screen).toBe('undo-remove');
    } else {
      expect(screen.getByText('seen on the panel. The factory reset will remove Glassworks instead.')).toBeTruthy();
      await act(() => s.undoContinue());
      expect(s.store.state.screen).toBe('connect');
    }
    s.close();
  });
});
