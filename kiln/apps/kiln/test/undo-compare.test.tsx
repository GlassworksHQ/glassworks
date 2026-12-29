// @vitest-environment jsdom
// Part 2 (#5146): ADB firmware mismatch stop + matching-backup offer, recovery-mode boot mismatch refusal
// with loader put-back and two-step "Restore this one anyway", and per-frame compareBoot wiring.
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { s1Plus } from '@glassworks/aqara-s1-plus-installer';
import { dahuaVth5341g } from '@glassworks/dahua-vth5341g-installer';
import { shellyX1i } from '@glassworks/shelly-wall-display-x1i-installer';
import { shellyX2i } from '@glassworks/shelly-wall-display-x2i-installer';
import { shellyXl } from '@glassworks/shelly-wall-display-xl-installer';
import { nspanel } from '@glassworks/sonoff-nspanel-pro-120-installer';
import { sonoffGen2 } from '@glassworks/sonoff-nspanel-pro-gen2-installer';
import { Fastboot } from '@glassworks/fastboot';
import { FelDevice } from '@glassworks/fel';
import { FakeBrom, FakeUboot, makeSpl } from '@glassworks/fel/fakes';
import { BackupStore, backupFile, type BackupMeta } from '@glassworks/kiln-core';
import { installFakeIdb } from '../../../packages/kiln-core/test/fakeIdb';
import { frame as s1PlusUi } from './s1-frame';
import { demoBootImage } from '../src/wizard/demo';
import { Session } from '../src/wizard/session';
import { initial } from '../src/wizard/state';
import { Wizard } from '../src/wizard/Wizard';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});

let restoreIdb: (() => void) | undefined;
afterEach(() => {
  cleanup();
  restoreIdb?.();
  restoreIdb = undefined;
});

function makeBoot(kernelByte: number): Uint8Array {
  const b = demoBootImage(64 << 10);
  const dv = new DataView(b.buffer);
  dv.setUint32(8, 256, true); // kernel_size = 256
  // Move ramdisk to page 2 (offset 8192) since page 1 (offset 4096) now holds kernel
  const ramdisk = b.slice(4096, 4096 + dv.getUint32(16, true));
  b.fill(0, 4096, 8192);
  b.fill(kernelByte, 4096, 4096 + 256);
  b.set(ramdisk, 8192);
  return b;
}

async function saveBackup(store: BackupStore, id: string, created: string, kernelByte: number, firmware?: string) {
  const parts: Record<string, Uint8Array> = {
    boot: makeBoot(kernelByte),
    vbmeta: new Uint8Array(4096).fill(kernelByte),
    bootloader: new Uint8Array(4096).fill(kernelByte),
  };
  const files = await Promise.all(Object.entries(parts).map(([p, d]) => backupFile(p, d)));
  const meta: BackupMeta = {
    id, created, bootWasPatched: false, ...(firmware ? { firmware } : {}),
    files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
  };
  await store.save(meta, files);
  return { meta, files };
}

describe('every wizard frame wires recovery-mode boot comparison', () => {
  it.each([
    ['aqara-s1-plus', s1Plus],
    ['shelly-wall-display-xl', shellyXl],
    ['shelly-wall-display-x1i', shellyX1i],
    ['shelly-wall-display-x2i', shellyX2i],
    ['sonoff-nspanel-pro-120', nspanel],
    ['sonoff-nspanel-pro-gen2', sonoffGen2],
    ['dahua-vth5341g', dahuaVth5341g],
  ])('%s recipe has backup.compareBoot', (_id, recipe) => {
    expect(typeof recipe.backup.compareBoot).toBe('function');
  });
});

describe('ADB firmware check in Remove Glassworks', () => {
  it('stops before giving back when firmware differs and offers the matching saved backup', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('adb-mismatch-db');
    const fwOld = await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x11, '4.5.80');
    const fwNew = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x22, '4.6.20');

    const giveBack = vi.fn(async () => ({ app: 'removed' as const, note: 'Glassworks is removed.' }));
    const panel = {
      run: vi.fn(async (cmd: string) => ({ out: cmd === 'getprop ro.build.display.id' ? '4.6.20\n' : '', code: 0 })),
      push: vi.fn(async () => {}),
      close: vi.fn(async () => {}),
    };
    const recipe = { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => false } };
    const frame = { ...s1PlusUi, recipe, giveBack };
    const s = new Session({
      recipe, frame,
      requestFel: () => new Promise(() => {}),
      asset: async () => new Uint8Array(0), hasAsset: async () => false,
      backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      devices: { knownFastboot: async () => undefined, requestFastboot: () => new Promise(() => {}), knownAdb: async () => undefined, requestAdb: async () => panel },
    }, initial('undo'));

    render(<Wizard session={s} frame={frame} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());
    await new Promise((r) => setTimeout(r)); // adb key loads

    // User intentionally picks the older 4.5.80 backup while panel runs 4.6.20
    await act(() => s.undoSelectBrowser(fwOld.meta.id));
    await act(() => s.undoContinue());
    expect(s.store.state.screen).toBe('undo-remove');

    await act(() => s.undoRemove());
    expect(giveBack).not.toHaveBeenCalled();
    expect(s.store.state.changed).toBeUndefined();
    expect(s.store.state.undo.locked).toBeFalsy();
    expect(screen.getByText('This backup is from a different firmware version')).toBeTruthy();
    expect(screen.getByText(/You have a saved backup from 4\.6\.20/)).toBeTruthy();

    // Clicking "Use matching backup" switches to fwNew cleanly
    fireEvent.click(screen.getByRole('button', { name: 'Use matching backup' }));
    await vi.waitFor(() => expect(s.store.state.undo.selectedId).toBe(fwNew.meta.id));
    expect(s.store.state.undo.firmwareMismatch).toBeUndefined();

    // Now Remove Glassworks runs cleanly because panel (4.6.20) matches fwNew (4.6.20)
    await act(() => s.undoRemove());
    expect(giveBack).toHaveBeenCalledTimes(1);
    expect(s.store.state.screen).toBe('connect');
    s.close();
  });

  it('stops and offers Choose another backup when no saved backup matches the panel firmware', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('adb-mismatch-nomatch-db');
    await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x11, '4.5.80');

    const giveBack = vi.fn(async () => ({ app: 'removed' as const, note: 'Glassworks is removed.' }));
    const panel = {
      run: vi.fn(async (cmd: string) => ({ out: cmd === 'getprop ro.build.display.id' ? '4.7.00\n' : '', code: 0 })),
      push: vi.fn(async () => {}),
      close: vi.fn(async () => {}),
    };
    const recipe = { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => false } };
    const frame = { ...s1PlusUi, recipe, giveBack };
    const s = new Session({
      recipe, frame,
      requestFel: () => new Promise(() => {}),
      asset: async () => new Uint8Array(0), hasAsset: async () => false,
      backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      devices: { knownFastboot: async () => undefined, requestFastboot: () => new Promise(() => {}), knownAdb: async () => undefined, requestAdb: async () => panel },
    }, initial('undo'));

    render(<Wizard session={s} frame={frame} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());
    await new Promise((r) => setTimeout(r));
    await act(() => s.undoContinue());
    await act(() => s.undoRemove());

    expect(giveBack).not.toHaveBeenCalled();
    expect(screen.queryByRole('button', { name: 'Use matching backup' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Choose another backup' })).toBeTruthy();
    s.close();
  });
});

describe('Recovery-mode boot mismatch UI and two-step Restore this one anyway', () => {
  it('stops with nothing written, offers Choose another backup and a two-step Restore this one anyway that completes restore', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('recovery-mismatch-db');
    await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x11);

    // Panel currently has a different kernel (0x22)
    const uboot = new FakeUboot([
      ['boot', makeBoot(0x22)],
      ['vbmeta', new Uint8Array(4096)],
      ['bootloader', new Uint8Array(4096)],
      ['super', 0x60000000],
    ]);
    let loaderRestored = false;
    const recipe = {
      ...s1Plus,
      backup: { ...s1Plus.backup, isPatched: async () => false },
      restoreLoader: async () => { loaderRestored = true; },
    };
    const frame = { ...s1PlusUi, recipe };
    const s = new Session({
      recipe, frame,
      requestFel: async () => new FelDevice(new FakeBrom()),
      asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
      hasAsset: async () => true,
      backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      sleep: () => new Promise((r) => setTimeout(r, 0)),
      devices: {
        knownFastboot: async () => new Fastboot(uboot),
        requestFastboot: async () => new Fastboot(uboot),
        knownAdb: async () => undefined,
        requestAdb: async () => { throw new Error('unused'); },
      },
    }, initial('undo'));
    vi.spyOn(console, 'error').mockImplementation(() => {});

    render(<Wizard session={s} frame={frame} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());
    s.store.dispatch({ type: 'go', screen: 'connect', flow: 'undo' });

    // First attempt: boot mismatch stops before any write and puts loader back
    await act(() => s.connectFel());
    expect(uboot.flashed).toEqual([]);
    expect(loaderRestored).toBe(true);
    expect(s.store.state.screen).toBe('error');
    expect(screen.getByText('This backup doesn\'t match your panel')).toBeTruthy();
    expect(screen.getAllByText(/a different kernel/).length).toBeGreaterThan(0);
    expect(screen.getByRole('button', { name: 'Choose another backup' })).toBeTruthy();

    // Two-step escape hatch: first expand, then confirm "Restore this one anyway"
    expect(screen.queryByRole('button', { name: 'Restore this one anyway' })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Restore this one anyway…' }));
    fireEvent.click(screen.getByRole('button', { name: 'Restore this one anyway' }));
    expect(s.store.state.screen).toBe('connect');
    expect(s.store.state.undo.allowBootMismatch).toBe(true);

    // Second attempt proceeds with restore
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('done');
    expect(uboot.flashed).toEqual(['boot', 'vbmeta', 'bootloader']);
    s.close();
  });
});
