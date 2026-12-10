// @vitest-environment jsdom
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { AdbKey } from '@glassworks/adb';
import type { InstallerLink, KilnFrame, LoaderDevice } from '@glassworks/kiln-core';
import { kilnFrame as xlFrame } from '@glassworks/shelly-wall-display-xl-installer/kiln';
import { YourTurn } from '../src/wizard/screens';
import { Session, type SessionDeps } from '../src/wizard/session';
import { initial } from '../src/wizard/state';
import { canonical, onNavigate, stepOf } from '../src/wizard/routes';

const KEY = {} as AdbKey;

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

function stubSession(overrides: {
  bootBytes?: Uint8Array;
  isPatched?: boolean;
  frame?: KilnFrame;
} = {}) {
  const boot = overrides.bootBytes ?? new Uint8Array([1, 2, 3, 4]);
  const copyA = new Uint8Array([9, 9, 9, 9]);
  const calls: string[] = [];
  const fb: InstallerLink = {
    log: () => {},
    getvar: async () => '',
    partitionSize: async () => 4,
    readPartition: async (name) => {
      calls.push(`read:${name}`);
      return name === 'boot' ? new Uint8Array(boot) : new Uint8Array(copyA);
    },
    flashVerified: async (name) => { calls.push(`flash:${name}`); },
    reboot: async () => { calls.push('reboot'); },
  };
  const fel: LoaderDevice = { log: () => {} };
  const baseFrame = overrides.frame ?? xlFrame;
  const frame: KilnFrame = {
    ...baseFrame,
    recipe: {
      ...baseFrame.recipe,
      fel: {
        ...baseFrame.recipe.fel,
        checkChip: async () => 'chip ok',
        boot: async () => { calls.push('unlock'); },
      },
      checkLayout: async () => 'layout ok',
      backup: {
        ...baseFrame.recipe.backup,
        isPatched: async () => overrides.isPatched ?? false,
      },
      restoreLoader: async () => { calls.push('restoreLoader'); },
    },
    rescueBoot: {
      assets: ['magisk'],
      patchBoot: async (b, asset) => {
        calls.push('patchBoot');
        await asset('magisk');
        return new Uint8Array(b.map((x) => x ^ 0xff));
      },
    },
  };
  const deps: SessionDeps = {
    recipe: frame.recipe,
    frame,
    devices: {
      knownFastboot: async () => fb,
      requestFastboot: async () => fb,
      knownAdb: async () => undefined,
      requestAdb: async () => { throw new Error('unused'); },
    },
    requestFel: async () => fel,
    asset: async (n) => { calls.push(`asset:${n}`); return new Uint8Array([7]); },
    hasAsset: async () => true,
    backups: { save: async () => {}, original: async () => undefined, files: async () => [] },
    loadKey: async () => KEY,
    sleep: async () => {},
    simulated: true,
  };
  return { session: new Session(deps), frame, calls };
}

describe('One last click driver help in YourTurn', () => {
  it('shows the Windows Zadig/Blake driver note on Windows and hides it on macOS', () => {
    const { session, frame } = stubSession();
    const s = { ...initial(), ask: { kind: 'adb' as const, busy: false } };

    vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue('Mozilla/5.0 (Windows NT 10.0; Win64; x64)');
    render(<YourTurn s={s} session={session} asks={frame.asks} driversGuide={frame.help.drivers} />);
    expect(screen.getByText(/One-time USB setup on Windows/)).toBeTruthy();
    expect(screen.getByText(/Zadig → Options → List All Devices/)).toBeTruthy();
    expect(screen.getByText(/Android is starting…/)).toBeTruthy();
    cleanup();

    vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue('Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0)');
    render(<YourTurn s={s} session={session} asks={frame.asks} driversGuide={frame.help.drivers} />);
    expect(screen.queryByText(/One-time USB setup on Windows/)).toBeNull();
    expect(screen.getByText(/Android is starting…/)).toBeTruthy();
  });
});

describe('One-boot launcher rescue flow', () => {
  it('routes /rescue into the rescue connect screen', () => {
    expect(stepOf('/rescue')).toBe('rescue');
    expect(onNavigate(initial(), false, 'rescue')).toEqual({ kind: 'enter', step: 'rescue', fresh: false });
    const { session } = stubSession();
    session.openRescue();
    expect(session.store.get().flow).toBe('rescue');
    expect(canonical(session.store.get())).toBe('rescue');
  });

  it('reads stock boot twice, patches rescue image, flashes boot & stock Copy A, and reboots', async () => {
    const { session, calls } = stubSession();
    session.openRescue();
    await session.connectFel();
    expect(calls).toEqual([
      'unlock',
      'asset:magisk',
      'read:boot',
      'read:boot',
      'read:uboot_a',
      'patchBoot',
      'flash:boot',
      'flash:uboot_a',
      'reboot',
    ]);
    const st = session.store.get();
    expect(st.screen).toBe('done');
    expect(st.done?.title).toBe(xlFrame.rescue?.doneTitle);
  });

  it('refuses an already-patched boot image and restores stock loader without writing boot', async () => {
    const { session, calls } = stubSession({ isPatched: true });
    session.openRescue();
    await session.connectFel();
    expect(calls).toContain('restoreLoader');
    expect(calls).not.toContain('flash:boot');
    expect(calls).not.toContain('patchBoot');
    expect(session.store.get().screen).toBe('error');
  });
});
