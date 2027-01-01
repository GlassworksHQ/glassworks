// @vitest-environment jsdom
// After a radio stop, the frame agent may be writing the radio's firmware, and recovery mode starts with the panel unplugged.
// So nothing on the Remove step leads there, and a panel that doesn't answer isn't taken for a dead one, until the radio was
// read and is fine, or RADIO_HOLD_MS is up: an agent can repeat a harmless error forever. Through the real screen and session.
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { RadioStop } from '@glassworks/app-adb';
import { s1Plus } from '@glassworks/aqara-s1-plus-installer';
import { Refused, backupFile, type BackupMeta } from '@glassworks/kiln-core';
import { demoBootImage } from '../src/wizard/demo';
import { registry } from '../src/wizard/registry';
import { Session } from '../src/wizard/session';
import { RADIO_HOLD_MS, initial, undoDone } from '../src/wizard/state';
import { Wizard } from '../src/wizard/Wizard';
import { frame as s1PlusUi } from './s1-frame';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));
beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});
beforeEach(() => { vi.useFakeTimers({ shouldAdvanceTime: true }); });
afterEach(() => { cleanup(); registry.clear(); localStorage.clear(); vi.useRealTimers(); });

type Try = Error | 'done' | { pick: Error };
const ONLY_KEEP = { depths: ['keep'] as const };

/** `tries`: what each Remove does, in order. `keepOnly`: a frame without a factory reset, as the two SONOFF panels are. */
async function open(tries: Try[], o: { keepOnly?: boolean; depth?: 'keep' | 'factory' } = {}) {
  const parts = { boot: demoBootImage(), vbmeta: new Uint8Array(4096), bootloader: new Uint8Array(4096) };
  const files = await Promise.all(Object.entries(parts).map(([p, d]) => backupFile(p, d)));
  const meta: BackupMeta = { id: 's1-backup-20261202-090000', created: '', bootWasPatched: false, firmware: '4.5.80', files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })) };
  const panel = { run: async () => ({ out: '', code: 0 }), push: async () => {}, close: async () => {} };
  const giveBack = vi.fn(async () => {
    const t = tries.shift();
    if (t instanceof Error) throw t;
    return { app: 'removed' as const, note: 'Glassworks is removed.' };
  });
  const recipe = { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => false } };
  const frame = { ...s1PlusUi, recipe, giveBack, ...(o.keepOnly ? { wayBack: ONLY_KEEP } : {}) };
  const requestAdb = vi.fn(async () => {
    const t = tries[0];
    if (t && typeof t === 'object' && 'pick' in t) { tries.shift(); throw t.pick; }
    return panel;
  });
  const s = new Session({
    recipe, frame, requestFel: () => new Promise(() => {}), asset: async () => new Uint8Array(0), hasAsset: async () => false,
    backups: { save: async () => {}, original: async () => meta, files: async () => files },
    loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
    devices: { knownFastboot: async () => undefined, requestFastboot: () => new Promise(() => {}), knownAdb: async () => undefined, requestAdb },
  }, initial('undo'));
  render(<Wizard session={s} frame={frame} base="/aqara-s1-plus" />);
  await act(() => s.openUndo(o.depth ?? 'keep'));
  await vi.waitFor(() => expect(s.store.state.undo.ready).toBe(true));
  await act(async () => { await vi.advanceTimersByTimeAsync(10); }); // the adb key loads
  await act(() => s.undoContinue());
  const remove = () => act(() => s.undoRemove());
  const at = () => s.store.state.screen;
  return { s, remove, at, giveBack };
}
const WAIT = /^Leave your panel on and plugged in, then try Undo again in a few minutes/;
const SKIP = /Skip this|Skip and restore|won't start/;
const skip = () => screen.queryByRole('button', { name: SKIP });
const skipText = () => screen.queryByText(/Skip only if|you can skip this step/);
const wait = () => new RadioStop('wait', 'error off: OpenThread shutdown not confirmed, retrying');
const lost = () => new Error('The device was disconnected.');
const pass = (ms: number) => act(async () => { await vi.advanceTimersByTimeAsync(ms); });

const FRAMES = [['a panel that only keeps its settings', { keepOnly: true }], ['before a factory reset', { depth: 'factory' }]] as const;

describe.each(FRAMES)('%s', (_, o) => {
  it('a "wait" stop takes the skip away, button and words, and refuses it in the session too', async () => {
    const { s, remove, at } = await open([wait()], o);
    expect(skip()).toBeTruthy();
    await remove();
    expect(screen.getByText(WAIT)).toBeTruthy();
    expect(skip()).toBeNull();
    expect(skipText()).toBeNull();
    await act(() => s.undoSkipRemove());
    await act(() => s.undoSwitchToFactory());
    expect(at()).toBe('undo-remove');
    expect(s.store.state.undo.skipped).toBeFalsy();
    expect(screen.getByRole('button', { name: 'Try again' })).toBeTruthy();
    s.close();
  });

  it('both come back by themselves after five minutes, on the open page, and work', async () => {
    const { s, remove, at } = await open([wait()], o);
    await remove();
    await pass(RADIO_HOLD_MS - 5_000);
    expect(skip()).toBeNull();
    await pass(6_000);
    expect(skip()).toBeTruthy();
    expect(skipText()).toBeTruthy();
    await act(async () => { fireEvent.click(skip()!); });
    await vi.waitFor(() => expect(at()).toBe('connect'));
    s.close();
  });

  it('trying again and again into the same error never starts the five minutes again', async () => {
    const { s, remove } = await open([wait(), wait(), wait()], o);
    await remove();
    for (let i = 0; i < 2; i++) { await pass(RADIO_HOLD_MS / 3); await remove(); }
    expect(skip()).toBeNull();
    await pass(RADIO_HOLD_MS / 3 + 1_000);
    expect(skip()).toBeTruthy();
    s.close();
  });

  it.each([['the connection fails', lost()], ['the panel is not in the list', { pick: new DOMException('No device selected.', 'NotFoundError') }]] as [string, Try][],
  )('Try again at once and %s: still "leave it on", and no way on', async (__, next) => {
    const { s, remove, at } = await open([wait(), next], o);
    await remove();
    await remove();
    expect(screen.getByText(WAIT)).toBeTruthy();
    expect(screen.queryByText(/can't see your panel|couldn't connect|factory reset will remove/)).toBeNull();
    expect(s.store.state.undo.tried).toBe(false);
    expect(skip()).toBeNull();
    // nor by way of the backup page, which counts a started removal as tried
    await act(() => s.openUndo());
    await vi.waitFor(() => expect(s.store.state.undo.ready).toBe(true));
    await act(() => s.undoContinue());
    expect(at()).toBe('undo-remove');
    s.close();
  });

  it('a radio that was read and is fine ends it', async () => {
    const { s, remove, at } = await open([wait(), 'done'], o);
    await remove();
    await remove();
    expect(s.store.state.undo.radioHold).toBeUndefined();
    expect(at()).toBe('connect');
    s.close();
  });

  it('a panel that is still starting keeps the skip, as it may never finish', async () => {
    const { s, remove, at } = await open([new RadioStop('booting', 'agent never started')], o);
    await remove();
    expect(screen.getByText(/until it has finished starting/)).toBeTruthy();
    expect(skip()).toBeTruthy();
    await act(async () => { fireEvent.click(skip()!); });
    await vi.waitFor(() => expect(at()).toBe('connect'));
    expect(s.store.state.undo).toMatchObject({ skipped: true, radioHold: undefined });
    s.close();
  });

  it('...but when it then does not answer, the agent may have come up: "leave it on", for the rest of the time', async () => {
    const { s, remove } = await open([new RadioStop('booting', 'agent never started'), lost()], o);
    await remove();
    await remove();
    expect(screen.getByText(WAIT)).toBeTruthy();
    expect(skip()).toBeNull();
    await pass(RADIO_HOLD_MS + 1_000);
    expect(skip()).toBeTruthy();
    s.close();
  });
});

describe('a restart Kiln asked for', () => {
  it('makes the agent write by itself: a connection that drops then is no reason to look at the cable', async () => {
    const { s, remove } = await open([new RadioStop('restart', 'error off: unrecognized radio, no write'), lost()], { keepOnly: true });
    await remove();
    expect(screen.getByText('Your panel needs a restart')).toBeTruthy();
    await remove();
    expect(screen.getByText(WAIT)).toBeTruthy();
    expect(screen.queryByText(/Make sure your panel is on/)).toBeNull();
    s.close();
  });

  it('before a factory reset nothing is asked for: nothing writes, so it goes on', async () => {
    const { s, remove, at } = await open([new RadioStop('restart', 'The agent stopped')], { depth: 'factory' });
    await remove();
    expect(s.store.state.undo.radioHold).toBeUndefined();
    await act(() => s.undoContinue());
    expect(at()).toBe('connect');
    s.close();
  });
});

describe('a radio that stays as it is', () => {
  it('no original image on the panel: the factory reset the page names is there, and goes on', async () => {
    const { s, remove, at } = await open([new RadioStop('noImage', 'no stock rollback target was found')]);
    await remove();
    expect(screen.getByText(/^Use a factory reset to go on\./)).toBeTruthy();
    await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Use factory reset' })); });
    await vi.waitFor(() => expect(at()).toBe('connect'));
    expect(undoDone(s.store.state.undo, s1PlusUi).radioWarning).toBe('unconfirmed');
    s.close();
  });

  it.each([['controller-restored', undefined], ['controller-unconfirmed', 'unconfirmed']] as const)('Done after %s warns: %s', async (completed, warning) => {
    const { s, giveBack, remove, at } = await open([]);
    giveBack.mockImplementationOnce((async (_p: unknown, on: (s: string, d?: string, c?: string) => void) => {
      on('Removing', undefined, completed);
      return { app: 'removed', note: 'Glassworks is removed.', left: [{ what: 'network-check', why: 'unconfirmed' }] };
    }) as never);
    await remove();
    expect(at()).toBe('connect');
    const done = undoDone(s.store.state.undo, s1PlusUi);
    expect(done.radioWarning).toBe(warning);
    expect(done.left).toHaveLength(1); // what else is left stays on the page
    s.close();
  });
});

describe('without a radio stop, or after its time', () => {
  it('a connection error reads as it always did', async () => {
    const { s, remove } = await open([lost()], { keepOnly: true });
    await remove();
    expect(screen.getByText("Kiln couldn't connect to your panel")).toBeTruthy();
    expect(skip()).toBeTruthy();
    s.close();
  });

  it('a dead panel is one again once the time is up', async () => {
    const { s, remove, at } = await open([wait(), lost()], { depth: 'factory' });
    await remove();
    await pass(RADIO_HOLD_MS + 1_000);
    await remove();
    expect(screen.getByText("Kiln can't see your panel")).toBeTruthy();
    await act(() => s.undoContinue());
    expect(at()).toBe('connect');
    s.close();
  });

  it('a panel that answers and refuses says why, also while the radio may be written', async () => {
    const { s, remove } = await open([wait(), new Refused('eWeLink must be enabled for Undo.')], { keepOnly: true });
    await remove();
    await remove();
    expect(screen.getByText(/eWeLink must be enabled for Undo/)).toBeTruthy();
    expect(skip()).toBeNull();
    s.close();
  });

  it('a stop after the radio step is not about the radio any more', async () => {
    const { s, giveBack, remove } = await open([wait()], { keepOnly: true });
    await remove();
    giveBack.mockImplementationOnce((async (_p: unknown, on: (s: string, d?: string, c?: 'controller-restored') => void) => {
      on('', undefined, 'controller-restored');
      throw new Error('Android did not remove the app.');
    }) as never);
    await remove();
    expect(screen.getByText(/Android did not remove the app/)).toBeTruthy();
    expect(skip()).toBeTruthy();
    s.close();
  });
});
