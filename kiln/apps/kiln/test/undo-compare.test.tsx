// @vitest-environment jsdom
// Undo compares the backup with the panel before it writes (#5146):
// - ADB firmware mismatch stop + matching-backup offer + two-step "Use this one anyway" + file backup stop
// - Multi-property firmware comparison avoids false mismatch
// - appsBack preserved across recovery boot mismatch -> pick another -> straight to recovery -> restored
// - Plain mismatch copy without English {summary} in fix + interrupted-Undo guidance under Restore anyway
// - Progress shown while reading boot ("Checking that this backup fits your panel")
// - Bound bootOverride cleared on cancelled USB picker and rejects different panel hash
// - Unreadable boot stops visibly with "Restore this backup" and "Choose another backup"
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
import { BackupStore, backupFile, backupZip, type BackupFile, type BackupMeta } from '@glassworks/kiln-core';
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

async function blobToJsdomFile(blob: Blob, name: string): Promise<File> {
  const bytes = await new Promise<ArrayBuffer>((resolve, reject) => {
    const fr = new FileReader();
    fr.onload = () => { resolve(fr.result as ArrayBuffer); };
    fr.onerror = () => { reject(fr.error); };
    fr.readAsArrayBuffer(blob);
  });
  return Object.assign(new File([bytes], name), { arrayBuffer: async () => bytes });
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
  it('stops before giving back when firmware differs, offers matching backup AND two-step "Use this one anyway"', async () => {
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
    await new Promise((r) => setTimeout(r));
    await act(() => s.undoSelectBrowser(fwOld.meta.id));
    await act(() => s.undoContinue());
    await act(() => s.undoRemove());

    expect(giveBack).not.toHaveBeenCalled();
    expect(s.store.state.undo.firmwareMismatch).toEqual({ panel: '4.6.20', backup: '4.5.80', matchingId: fwNew.meta.id });
    expect(screen.getByRole('button', { name: 'Use matching backup' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Use this one anyway…' })).toBeTruthy();

    // Clicking "Use matching backup" switches to fwNew (4.6.20)
    fireEvent.click(screen.getByRole('button', { name: 'Use matching backup' }));
    await vi.waitFor(() => expect(s.store.state.undo.selectedId).toBe(fwNew.meta.id));
    await act(() => s.undoRemove());
    expect(giveBack).toHaveBeenCalledTimes(1);
    expect(s.store.state.screen).toBe('connect');
    s.close();
  });

  it('with one backup and no match, two-step "Use this one anyway" passes the ADB stop while recovery boot comparison still runs', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('adb-mismatch-anyway-db');
    await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x11, '4.5.80');

    const giveBack = vi.fn(async () => ({ app: 'removed' as const, note: 'Glassworks is removed.' }));
    const panel = {
      run: vi.fn(async (cmd: string) => ({ out: cmd === 'getprop ro.build.display.id' ? '4.7.00\n' : '', code: 0 })),
      push: vi.fn(async () => {}),
      close: vi.fn(async () => {}),
    };
    const uboot = new FakeUboot([
      ['boot', makeBoot(0x22)], // different kernel in recovery!
      ['vbmeta', new Uint8Array(4096)],
      ['bootloader', new Uint8Array(4096)],
      ['misc', new Uint8Array(4096)],
      ['super', 0x60000000],
    ]);
    const recipe = { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => false } };
    const frame = { ...s1PlusUi, recipe, giveBack };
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
        requestAdb: async () => panel,
      },
    }, initial('undo'));
    vi.spyOn(console, 'error').mockImplementation(() => {});

    render(<Wizard session={s} frame={frame} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());
    await new Promise((r) => setTimeout(r));
    await act(() => s.undoContinue());
    await act(() => s.undoRemove());

    expect(giveBack).not.toHaveBeenCalled();
    expect(screen.queryByRole('button', { name: 'Use matching backup' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Choose another backup' })).toBeTruthy();

    // Expand and confirm two-step "Use this one anyway"
    expect(screen.queryByRole('button', { name: 'Use this one anyway' })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Use this one anyway…' }));
    fireEvent.click(screen.getByRole('button', { name: 'Use this one anyway' }));
    await vi.waitFor(() => expect(s.store.state.screen).toBe('connect'));
    expect(giveBack).toHaveBeenCalledTimes(1);

    // Recovery-mode boot comparison STILL runs and stops because the kernel differs!
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('error');
    expect(s.store.state.failure?.bootCheckStop?.kind).toBe('mismatch');
    expect(uboot.flashed).toEqual([]);
    s.close();
  });

  it('a file backup with firmware in backup.json also triggers the ADB version stop', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('adb-file-fw-db');
    const saved = await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x11, '4.5.80');
    const zipFile = await blobToJsdomFile(backupZip(saved.meta, saved.files), 's1-backup-20261110-090000.zip');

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
      backups: { save: async () => {}, original: async () => undefined, files: async () => [] },
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      devices: { knownFastboot: async () => undefined, requestFastboot: () => new Promise(() => {}), knownAdb: async () => undefined, requestAdb: async () => panel },
    }, initial('undo'));

    await s.openUndo();
    await new Promise((r) => setTimeout(r));
    await s.undoFromFile(zipFile);
    await s.undoContinue();
    await s.undoRemove();

    expect(giveBack).not.toHaveBeenCalled();
    expect(s.store.state.undo.firmwareMismatch).toEqual({ panel: '4.7.00', backup: '4.5.80' });
    s.close();
  });

  it('compares against all firmwareProps so a fallback-recorded value never causes a false mismatch', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('adb-multiprop-db');
    // Backup recorded fallback ro.product.version = 'ns_relay_4.7.0'
    await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x11, 'ns_relay_4.7.0');

    const giveBack = vi.fn(async () => ({ app: 'removed' as const, note: 'Glassworks is removed.' }));
    const panel = {
      run: vi.fn(async (cmd: string) => ({
        out: cmd === 'getprop ro.build.display.id' ? '4.7.0\n'
          : cmd === 'getprop ro.product.version' ? 'ns_relay_4.7.0\n' : '',
        code: 0,
      })),
      push: vi.fn(async () => {}),
      close: vi.fn(async () => {}),
    };
    const recipe = { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => false } };
    const frame = { ...s1PlusUi, recipe, firmwareProps: ['ro.build.display.id', 'ro.product.version'] as const, giveBack };
    const s = new Session({
      recipe, frame,
      requestFel: () => new Promise(() => {}),
      asset: async () => new Uint8Array(0), hasAsset: async () => false,
      backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      devices: { knownFastboot: async () => undefined, requestFastboot: () => new Promise(() => {}), knownAdb: async () => undefined, requestAdb: async () => panel },
    }, initial('undo'));

    await s.openUndo();
    await new Promise((r) => setTimeout(r));
    await s.undoContinue();
    await s.undoRemove();

    expect(s.store.state.undo.firmwareMismatch).toBeUndefined();
    expect(giveBack).toHaveBeenCalledTimes(1);
    expect(s.store.state.screen).toBe('connect');
    s.close();
  });
});

describe('Recovery-mode boot comparison UI, bound override, unreadable stop, and appsBack preservation', () => {
  it('plain mismatch copy drops {summary} from fix, mentions interrupted Undo under Restore anyway, clears bound override on cancel, and rejects a different panel', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('recovery-bound-db');
    await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x11);

    let panelBoot = makeBoot(0x22);
    let cancelPicker = false;
    let uboot!: FakeUboot;
    const makeUboot = () => {
      uboot = new FakeUboot([
        ['boot', panelBoot],
        ['vbmeta', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);
      return uboot;
    };
    const recipe = { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => false } };
    const frame = { ...s1PlusUi, recipe };
    const s = new Session({
      recipe, frame,
      requestFel: async () => {
        if (cancelPicker) throw new DOMException('No device selected.', 'NotFoundError');
        return new FelDevice(new FakeBrom());
      },
      asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
      hasAsset: async () => true,
      backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      sleep: () => new Promise((r) => setTimeout(r, 0)),
      devices: {
        knownFastboot: async () => new Fastboot(makeUboot()),
        requestFastboot: async () => new Fastboot(makeUboot()),
        knownAdb: async () => undefined,
        requestAdb: async () => { throw new Error('unused'); },
      },
    }, initial('undo'));
    vi.spyOn(console, 'error').mockImplementation(() => {});

    const progressTitles: string[] = [];
    s.store.subscribe(() => {
      const title = s.store.state.progress.title;
      if (title && !progressTitles.includes(title)) progressTitles.push(title);
    });

    render(<Wizard session={s} frame={frame} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());
    await act(() => s.undoContinue());
    await act(() => s.undoSkipRemove());

    // First attempt: boot mismatch stops before any write; progress reported checking boot
    await act(() => s.connectFel());
    expect(uboot.flashed).toEqual([]);
    expect(progressTitles).toContain('Checking that this backup fits your panel');
    expect(s.store.state.screen).toBe('error');
    // Fix text is plain without "{summary}" ("a different kernel" stays in f.raw under More help)
    expect(s.store.state.failure?.fix).not.toContain('kernel');
    expect(s.store.state.failure?.raw).toContain('a different kernel');

    // Expand two-step "Restore this one anyway": mentions interrupted Undo with this same backup
    fireEvent.click(screen.getByRole('button', { name: 'Restore this one anyway…' }));
    expect(screen.getByText(/earlier Undo with this same backup stopped partway/i)).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Restore this one anyway' }));
    expect(s.store.state.screen).toBe('connect');

    // Cancel the USB picker -> clears bound override, so next try on the same panel asks again!
    cancelPicker = true;
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('error');
    cancelPicker = false;
    s.retryConnection();
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('error');
    expect(s.store.state.failure?.bootCheckStop?.kind).toBe('mismatch');
    expect(uboot.flashed).toEqual([]);

    // Confirm again, then plug in a DIFFERENT panel (kernel 0x33) -> bound hash disagrees, STILL stops!
    fireEvent.click(screen.getByRole('button', { name: 'Restore this one anyway…' }));
    fireEvent.click(screen.getByRole('button', { name: 'Restore this one anyway' }));
    panelBoot = makeBoot(0x33);
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('error');
    expect(s.store.state.failure?.bootCheckStop?.kind).toBe('mismatch');
    expect(uboot.flashed).toEqual([]);

    // Confirm for panel 0x33 and keep panel 0x33 connected -> succeeds!
    fireEvent.click(screen.getByRole('button', { name: 'Restore this one anyway…' }));
    fireEvent.click(screen.getByRole('button', { name: 'Restore this one anyway' }));
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('done');
    expect(uboot.flashed).toEqual(['boot', 'vbmeta', 'bootloader']);
    s.close();
  });

  it('unreadable boot stops visibly with Choose another backup and bound Restore this backup', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('recovery-unreadable-db');
    await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x11);

    const uboot = new FakeUboot([
      ['boot', new Uint8Array(64 << 10)], // all zeros -> unreadable header
      ['vbmeta', new Uint8Array(4096)],
      ['bootloader', new Uint8Array(4096)],
      ['misc', new Uint8Array(4096)],
      ['super', 0x60000000],
    ]);
    const recipe = { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => false } };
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
    await act(() => s.undoContinue());
    await act(() => s.undoSkipRemove());

    await act(() => s.connectFel());
    expect(uboot.flashed).toEqual([]);
    expect(s.store.state.screen).toBe('error');
    expect(s.store.state.failure?.bootCheckStop?.kind).toBe('unreadable');
    expect(screen.getAllByText(/Kiln couldn't check whether this backup fits your panel\. That can happen if an earlier Undo stopped partway\./).length).toBeGreaterThan(0);
    expect(screen.getByRole('button', { name: 'Choose another backup' })).toBeTruthy();

    // Two-step "Restore this backup" proceeds on the same panel
    fireEvent.click(screen.getByRole('button', { name: 'Restore this backup…' }));
    fireEvent.click(screen.getByRole('button', { name: 'Restore this backup' }));
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('done');
    expect(uboot.flashed).toEqual(['boot', 'vbmeta', 'bootloader']);
    s.close();
  });

  it('give back -> recovery boot mismatch -> pick another backup -> straight to recovery (no second ADB) -> restored', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('recovery-point10-db');
    const right = await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x22);
    await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x11); // newest, wrong kernel!

    const giveBack = vi.fn(async () => ({ app: 'removed' as const, note: 'Glassworks is removed.' }));
    const adbPanel = { run: vi.fn(async () => ({ out: '', code: 0 })), push: vi.fn(async () => {}), close: vi.fn(async () => {}) };
    const requestAdb = vi.fn(async () => adbPanel);
    const uboot = new FakeUboot([
      ['boot', makeBoot(0x22)], // matches `right` (0x22), mismatches newest (0x11)
      ['vbmeta', new Uint8Array(4096)],
      ['bootloader', new Uint8Array(4096)],
      ['misc', new Uint8Array(4096)],
      ['super', 0x60000000],
    ]);
    const recipe = { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => false } };
    const frame = { ...s1PlusUi, recipe, giveBack };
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
        requestAdb,
      },
    }, initial('undo'));
    vi.spyOn(console, 'error').mockImplementation(() => {});

    render(<Wizard session={s} frame={frame} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());
    await new Promise((r) => setTimeout(r));
    s.store.dispatch({ type: 'undo', patch: { depth: 'keep' } });
    await act(() => s.undoContinue());
    await act(() => s.undoRemove());
    expect(giveBack).toHaveBeenCalledTimes(1);
    expect(s.store.state.undo.appsBack).toBe(true);
    expect(s.store.state.screen).toBe('connect');

    // First recovery attempt with newest (0x11) -> boot mismatch, nothing written!
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('error');
    expect(uboot.flashed).toEqual([]);

    // Click "Choose another backup" -> appsBack STAYS true!
    fireEvent.click(screen.getByRole('button', { name: 'Choose another backup' }));
    await vi.waitFor(() => expect(s.store.state.screen).toBe('undo'));
    await vi.waitFor(() => expect(s.store.state.undo.ready).toBe(true));
    expect(s.store.state.undo.appsBack).toBe(true);

    // Pick `right` (0x22) and click Continue -> goes STRAIGHT to Recovery without ADB!
    await act(() => s.undoSelectBrowser(right.meta.id));
    await act(() => s.undoContinue());
    expect(s.store.state.screen).toBe('connect');
    expect(requestAdb).toHaveBeenCalledTimes(1); // never asked for ADB a second time!

    // Connect and restore -> succeeds!
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('done');
    expect(uboot.flashed).toEqual(['boot', 'vbmeta', 'bootloader']);
    s.close();
  });

  it('on Remove Glassworks, BrowserAsk is hidden during version stop and comes back with "Use this one anyway"', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('adb-r2-point9-db');
    const oldBackup = await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x31, '4.5.80');
    const adbPanel = {
      run: vi.fn(async (cmd: string) => ({ out: cmd === 'getprop ro.build.display.id' ? '4.6.20\n' : '', code: 0 })),
      push: vi.fn(async () => {}),
      close: vi.fn(async () => {}),
    };
    const s = new Session({
      recipe: { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => false } },
      frame: { ...s1PlusUi, giveBack: vi.fn(async () => ({ app: 'removed' as const, note: 'Glassworks is removed.' })) },
      requestFel: () => new Promise(() => {}),
      asset: async () => new Uint8Array(0),
      hasAsset: async () => false,
      backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      devices: {
        knownFastboot: async () => undefined,
        requestFastboot: () => new Promise(() => {}),
        knownAdb: async () => undefined,
        requestAdb: async () => adbPanel,
      },
    }, initial('undo'));
    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());
    await new Promise((r) => setTimeout(r));
    await act(() => s.undoContinue());
    expect(s.store.state.undo.selectedId).toBe(oldBackup.meta.id);
    await act(() => s.undoRemove());
    expect(s.store.state.undo.firmwareMismatch).toEqual({ panel: '4.6.20', backup: '4.5.80' });

    expect(screen.queryByText('Your browser asks next')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Use this one anyway…' }));
    expect(screen.getByText('Your browser asks next')).toBeTruthy();
    s.close();
  });

  it('"Use matching backup" clears confirmedUndo, keeps step busy during slow read (ignoring Remove/Skip), and re-confirms earlier on failure', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('adb-r2-point6-db');
    const oldBackup = await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x31, '4.5.80');
    const matchingBackup = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x32, '4.6.20');

    const giveBack = vi.fn(async () => ({ app: 'removed' as const, note: 'Glassworks is removed.' }));
    const adbPanel = {
      run: vi.fn(async (cmd: string) => ({ out: cmd === 'getprop ro.build.display.id' ? '4.6.20\n' : '', code: 0 })),
      push: vi.fn(async () => {}),
      close: vi.fn(async () => {}),
    };
    const requestAdb = vi.fn(async () => adbPanel);
    const s = new Session({
      recipe: { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => false } },
      frame: { ...s1PlusUi, giveBack },
      requestFel: () => new Promise(() => {}),
      asset: async () => new Uint8Array(0),
      hasAsset: async () => false,
      backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      devices: {
        knownFastboot: async () => undefined,
        requestFastboot: () => new Promise(() => {}),
        knownAdb: async () => undefined,
        requestAdb,
      },
    }, initial('undo'));

    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());
    await new Promise((r) => setTimeout(r));
    s.store.dispatch({ type: 'undo', patch: { depth: 'factory' } });
    // Pick oldBackup (4.5.80), advance to Remove, trigger ADB mismatch (panel is 4.6.20)
    await act(() => s.undoSelectBrowser(oldBackup.meta.id));
    await act(() => s.undoContinue());
    await act(() => s.undoRemove());
    expect(s.store.state.undo.firmwareMismatch).toEqual({ panel: '4.6.20', backup: '4.5.80', matchingId: matchingBackup.meta.id });

    // Gate the matching backup read so it stays slow
    let releaseMatch!: () => void;
    const origFiles = store.files.bind(store);
    const spy = vi.spyOn(store, 'files').mockImplementationOnce(async (meta) => {
      await new Promise<void>((r) => { releaseMatch = r; });
      return origFiles(meta);
    });

    let switching!: Promise<void>;
    await act(async () => {
      switching = s.undoUseMatchingBackup(matchingBackup.meta.id);
      await Promise.resolve();
    });
    await vi.waitFor(() => expect(releaseMatch).toBeDefined());

    // confirmedUndo was cleared immediately, step is busy, and Remove / Skip are NOT shown and cannot fire!
    expect((s as unknown as { confirmedUndo?: unknown }).confirmedUndo).toBeUndefined();
    expect(screen.queryByRole('button', { name: /^Remove Glassworks$/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /^Skip/ })).toBeNull();
    // Even direct programmatic calls to undoRemove / undoSkipRemove during slow read are ignored
    const adbCallsBefore = requestAdb.mock.calls.length;
    await act(() => s.undoRemove());
    await act(() => s.undoSkipRemove());
    expect(requestAdb.mock.calls.length).toBe(adbCallsBefore);
    expect(s.store.state.screen).toBe('undo-remove');

    // Finish the slow read -> matching backup is confirmed and firmwareMismatch clears
    releaseMatch();
    await act(() => switching);
    expect(s.store.state.undo.selectedId).toBe(matchingBackup.meta.id);
    expect(s.store.state.undo.firmwareMismatch).toBeUndefined();
    expect((s as unknown as { confirmedUndo?: { id?: string } }).confirmedUndo?.id).toBe(matchingBackup.meta.id);
    spy.mockRestore();

    // Now test the failure branch: pick oldBackup, corrupt matchingBackup in storage BEFORE clicking Use matching backup -> fails on lazy read, re-confirms oldBackup with a sentence
    await act(() => s.openUndo());
    await act(() => s.undoSelectBrowser(oldBackup.meta.id));
    await act(() => s.undoContinue());
    const raw = idb.fake.rawStore('adb-r2-point6-db', 'files');
    const bootM = raw.get(`${matchingBackup.meta.id}/boot`) as BackupFile;
    const tampered = new Uint8Array(bootM.data); tampered[200] = (tampered.at(200) ?? 0) ^ 0xff;
    raw.set(`${matchingBackup.meta.id}/boot`, { ...bootM, data: tampered });

    await act(() => s.undoRemove());
    expect(s.store.state.undo.firmwareMismatch?.matchingId).toBe(matchingBackup.meta.id);
    await act(() => s.undoUseMatchingBackup(matchingBackup.meta.id));
    expect(s.store.state.undo.selectedId).toBe(oldBackup.meta.id);
    expect((s as unknown as { confirmedUndo?: { id?: string } }).confirmedUndo?.id).toBe(oldBackup.meta.id);
    expect(s.store.state.undo.note?.sub).toContain('damaged');
    expect(s.store.state.undo.firmwareMismatch).toEqual({ panel: '4.6.20', backup: '4.5.80' });
    s.close();
  });

  it('on the boot mismatch screen, "Restore this one anyway…" sits below the main "Choose another backup" button', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('recovery-r2-point8-db');
    await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x11);

    const uboot = new FakeUboot([
      ['boot', makeBoot(0x22)],
      ['vbmeta', new Uint8Array(4096)],
      ['bootloader', new Uint8Array(4096)],
      ['misc', new Uint8Array(4096)],
      ['super', 0x60000000],
    ]);
    const recipe = { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => false } };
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
    await act(() => s.undoContinue());
    await act(() => s.undoSkipRemove());
    await act(() => s.connectFel());

    const mainBtn = screen.getByRole('button', { name: 'Choose another backup' });
    const anywayTrigger = screen.getByRole('button', { name: 'Restore this one anyway…' });
    // anywayTrigger must come AFTER mainBtn in DOM order
    expect(Boolean(mainBtn.compareDocumentPosition(anywayTrigger) & Node.DOCUMENT_POSITION_FOLLOWING)).toBe(true);
    s.close();
  });

  it('a restore that stopped partway after writing offers "Your restore stopped partway" + "Continue this restore" on retry with the same backup', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('recovery-r2-point7-db');
    const b1 = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x11);
    const b2 = await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x33);

    const stockBoot = makeBoot(0x11);
    const halfWrittenBoot = makeBoot(0x11);
    halfWrittenBoot.fill(0xff, 4096 + 128, 4096 + 256); // intact header, half-written kernel -> compares as mismatch

    const uboot = new FakeUboot([
      ['boot', stockBoot.slice()],
      ['vbmeta', new Uint8Array(4096)],
      ['bootloader', new Uint8Array(4096)],
      ['misc', new Uint8Array(4096)],
      ['super', 0x60000000],
    ]);
    // First attempt: simulate USB cable slipping mid-boot-write (leaves halfWrittenBoot on panel)
    let dropFirstWrite = true;
    const makeFb = () => {
      const fb = new Fastboot(uboot);
      const origFlash = fb.flashVerified.bind(fb);
      fb.flashVerified = async (part, data, onProgress) => {
        if (dropFirstWrite && part === 'boot') {
          dropFirstWrite = false;
          onProgress?.('write', Math.floor(data.length / 2), data.length);
          // Leave half-written bytes on the panel and throw a USB disconnect
          await origFlash('boot', halfWrittenBoot);
          uboot.flashed.length = 0;
          throw new Error('transfer error: the device was disconnected');
        }
        return origFlash(part, data, onProgress);
      };
      return fb;
    };

    const recipe = { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => false } };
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
        knownFastboot: async () => makeFb(),
        requestFastboot: async () => makeFb(),
        knownAdb: async () => undefined,
        requestAdb: async () => { throw new Error('unused'); },
      },
    }, initial('undo'));
    vi.spyOn(console, 'error').mockImplementation(() => {});

    render(<Wizard session={s} frame={frame} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());
    expect(s.store.state.undo.selectedId).toBe(b1.meta.id);
    await act(() => s.undoContinue());
    await act(() => s.undoSkipRemove());

    // Attempt 1: cable slips mid-boot write
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('error');

    // User clicks Try again -> goes back to Connect with the same backup b1
    fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
    expect(s.store.state.screen).toBe('connect');

    // Attempt 2: compareBoot sees half-written boot -> mismatch, recognized as THIS same interrupted restore!
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('error');
    expect(s.store.state.failure?.bootCheckStop?.interrupted).toBe(true);
    expect(screen.getByRole('heading', { name: 'Your restore stopped partway' })).toBeTruthy();
    expect(screen.getAllByText(/Kiln was putting this backup back when it stopped, so your panel's software is half finished\. Continue with the same backup\./).length).toBeGreaterThan(0);
    const contBtn = screen.getByRole('button', { name: 'Continue this restore' });
    const otherBtn = screen.getByRole('button', { name: 'Choose another backup' });
    expect(contBtn.className).toContain('ember');
    expect(otherBtn.className).toContain('ghost');
    expect(screen.queryByRole('button', { name: 'Restore this one anyway…' })).toBeNull();

    // Clicking "Continue this restore" binds the override and completes the restore cleanly!
    fireEvent.click(contBtn);
    expect(s.store.state.screen).toBe('connect');
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('done');
    expect(uboot.flashed).toEqual(['boot', 'vbmeta', 'bootloader']);

    // Finished restore cleared interruptedRestoreId: a later mismatch with b2 shows normal mismatch, not interrupted
    await act(() => s.openUndo());
    await act(() => s.undoSelectBrowser(b2.meta.id));
    await act(() => s.undoContinue());
    await act(() => s.undoSkipRemove());
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('error');
    expect(s.store.state.failure?.bootCheckStop?.interrupted).toBeFalsy();
    expect(screen.getByRole('heading', { name: "This backup doesn't match your panel" })).toBeTruthy();
    s.close();
  });
});

describe('ZIP backup metadata, transient getprop retry, and skip preservation (#5146 fix round)', () => {
  async function makeZipFile(id: string, kernelByte: number, firmware?: string): Promise<File> {
    const parts: Record<string, Uint8Array> = {
      boot: makeBoot(kernelByte),
      vbmeta: new Uint8Array(4096).fill(kernelByte),
      bootloader: new Uint8Array(4096).fill(kernelByte),
    };
    const files = await Promise.all(Object.entries(parts).map(([p, d]) => backupFile(p, d)));
    const meta: BackupMeta = {
      id, created: '2026-12-10T10:00:00Z', bootWasPatched: false, ...(firmware ? { firmware } : {}),
      files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
    };
    return blobToJsdomFile(backupZip(meta, files), `${id}.zip`);
  }

  it('ZIP with firmware -> "Use browser backup" without firmware does not stop on the ZIP firmware', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('zip-to-browser-no-fw-db');
    await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x22); // no firmware recorded

    const zipA = await makeZipFile('s1-backup-20261110-090000', 0x11, '4.5.80');
    let giveBackCalled = false;
    const recipe = { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => false } };
    const frame = {
      ...s1PlusUi, recipe,
      giveBack: async () => { giveBackCalled = true; return { app: 'removed' as const, note: 'Glassworks is removed.' }; },
    };
    const s = new Session({
      recipe, frame,
      requestFel: () => new Promise(() => {}),
      asset: async () => new Uint8Array(0),
      hasAsset: async () => false,
      backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      devices: {
        knownFastboot: async () => undefined,
        requestFastboot: () => new Promise(() => {}),
        knownAdb: async () => undefined,
        requestAdb: async () => ({
          run: async (cmd: string) => (cmd.startsWith('getprop ') ? { out: '4.6.20\n', code: 0 } : { out: '', code: 0 }),
          push: async () => {},
        }),
      },
    }, initial('undo'));

    await act(() => s.openUndo());
    await new Promise((r) => setTimeout(r));
    await act(() => s.undoFromFile(zipA));
    expect(s.store.state.undo.source).toBe('file');

    // Switch back to the firmware-less browser backup: ZIP A's '4.5.80' must be dropped completely.
    await act(() => s.undoFromBrowser());
    expect(s.store.state.undo.source).toBe('browser');
    await act(() => s.undoContinue());
    await act(() => s.undoRemove());

    expect(giveBackCalled).toBe(true);
    expect(s.store.state.undo.firmwareMismatch).toBeUndefined();
    expect(s.store.state.screen).toBe('connect');
    s.close();
  });

  it('ZIP -> damaged ZIP keeps ZIP id and firmware, and ZIP id survives going back to Backup and interrupted restore', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('zip-damaged-keep-meta-db');
    const zipA = await makeZipFile('s1-backup-20261110-090000', 0x11, '4.5.80');
    const badZip = await blobToJsdomFile(new Blob([new Uint8Array([0, 1, 2, 3])]), 'broken.zip');

    const halfWrittenBoot = makeBoot(0x11);
    halfWrittenBoot.fill(0xff, 4096 + 128, 4096 + 256);
    const uboot = new FakeUboot([
      ['boot', makeBoot(0x11)],
      ['vbmeta', new Uint8Array(4096)],
      ['bootloader', new Uint8Array(4096)],
      ['misc', new Uint8Array(4096)],
      ['super', 0x60000000],
    ]);
    let dropFirstWrite = true;
    const makeFb = () => {
      const fb = new Fastboot(uboot);
      const origFlash = fb.flashVerified.bind(fb);
      fb.flashVerified = async (part, data, onProgress) => {
        if (dropFirstWrite && part === 'boot') {
          dropFirstWrite = false;
          onProgress?.('write', Math.floor(data.length / 2), data.length);
          await origFlash('boot', halfWrittenBoot);
          throw new Error('transfer error: the device was disconnected');
        }
        return origFlash(part, data, onProgress);
      };
      return fb;
    };

    let adbFw = '4.5.80';
    let giveBackCalls = 0;
    const recipe = { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => false } };
    const frame = {
      ...s1PlusUi, recipe,
      giveBack: async () => { giveBackCalls++; return { app: 'removed' as const, note: 'Glassworks is removed.' }; },
    };
    const s = new Session({
      recipe, frame,
      requestFel: async () => new FelDevice(new FakeBrom()),
      asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
      hasAsset: async () => true,
      backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      sleep: () => new Promise((r) => setTimeout(r, 0)),
      devices: {
        knownFastboot: async () => makeFb(),
        requestFastboot: async () => makeFb(),
        knownAdb: async () => undefined,
        requestAdb: async () => ({
          run: async (cmd: string) => (cmd.startsWith('getprop ') ? { out: `${adbFw}\n`, code: 0 } : { out: '', code: 0 }),
          push: async () => {},
        }),
      },
    }, initial('undo'));
    vi.spyOn(console, 'error').mockImplementation(() => {});

    await act(() => s.openUndo());
    await new Promise((r) => setTimeout(r));
    await act(() => s.undoFromFile(zipA));
    await act(() => s.undoContinue());
    await act(() => s.undoRemove());
    expect(giveBackCalls).toBe(1);
    expect(s.store.state.screen).toBe('connect');

    // Start restore and drop mid-boot write so interruptedRestoreId records ZIP A's id
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('error');

    // Go back to Backup step: ZIP A's id & firmware must survive openUndo's prevFile path
    await act(() => s.openUndo());
    expect(s.store.state.undo).toMatchObject({ source: 'file', ready: true, appsBack: true });

    // Pick a broken ZIP: ZIP A comes back WITH its id and firmware intact
    await act(() => s.undoFromFile(badZip));
    expect(s.store.state.undo).toMatchObject({ source: 'file', ready: true, note: { kind: 'err', usable: true } });

    // Continue -> Connect -> interrupted restore with ZIP A is still recognized!
    await act(() => s.undoContinue());
    expect(s.store.state.screen).toBe('connect');
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('error');
    expect(s.store.state.failure?.bootCheckStop?.interrupted).toBe(true);

    // And if the panel's firmware is now 4.6.20 and giveBack runs again with the restored ZIP A, the version check still stops!
    adbFw = '4.6.20';
    await act(() => s.undoRemove());
    expect(giveBackCalls).toBe(1);
    expect(s.store.state.undo.firmwareMismatch).toMatchObject({ panel: '4.6.20', backup: '4.5.80' });
    s.close();
  });

  it('"Use matching backup" that fails from a ZIP keeps the ZIP id and firmware intact', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('zip-match-fail-db');
    const badMatch = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x22, '4.6.20');

    const zipA = await makeZipFile('s1-backup-20261110-090000', 0x11, '4.5.80');
    let giveBackCalled = false;
    const recipe = { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => false } };
    const frame = {
      ...s1PlusUi, recipe,
      giveBack: async () => { giveBackCalled = true; return { app: 'removed' as const, note: '' }; },
    };
    const s = new Session({
      recipe, frame,
      requestFel: () => new Promise(() => {}),
      asset: async () => new Uint8Array(0),
      hasAsset: async () => false,
      backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      devices: {
        knownFastboot: async () => undefined,
        requestFastboot: () => new Promise(() => {}),
        knownAdb: async () => undefined,
        requestAdb: async () => ({
          run: async (cmd: string) => (cmd.startsWith('getprop ') ? { out: '4.6.20\n', code: 0 } : { out: '', code: 0 }),
          push: async () => {},
        }),
      },
    }, initial('undo'));

    await act(() => s.openUndo());
    await new Promise((r) => setTimeout(r));
    await act(() => s.undoFromFile(zipA));
    // Corrupt the matching browser backup after openUndo so undoUseMatchingBackup fails when switching to it
    const raw = idb.fake.rawStore('zip-match-fail-db', 'files');
    const entry = raw.get(`${badMatch.meta.id}/boot`) as BackupFile;
    raw.set(`${badMatch.meta.id}/boot`, { ...entry, data: new Uint8Array(entry.data.length).fill(0x99) });
    await act(() => s.undoContinue());
    await act(() => s.undoRemove());
    expect(s.store.state.undo.firmwareMismatch).toEqual({
      panel: '4.6.20', backup: '4.5.80', matchingId: badMatch.meta.id,
    });

    // Matching backup is damaged: switching fails and restores ZIP A WITH its id and firmware
    await act(() => s.undoUseMatchingBackup(badMatch.meta.id));
    expect(s.store.state.undo.source).toBe('file');
    expect(s.store.state.undo.firmwareMismatch).toEqual({ panel: '4.6.20', backup: '4.5.80' });

    // Retrying Remove Glassworks still checks ZIP A's firmware ('4.5.80') and stops!
    await act(() => s.undoRemove());
    expect(giveBackCalled).toBe(false);
    expect(s.store.state.undo.firmwareMismatch).toEqual({ panel: '4.6.20', backup: '4.5.80' });
    s.close();
  });

  it('one transient getprop failure on the recorded property retries once and does not stop a matching backup', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('getprop-retry-db');
    await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x11, '4.6.20');

    let giveBackCalled = false;
    let firstPropFailed = false;
    const recipe = { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => false } };
    const frame = {
      ...s1PlusUi, recipe, firmwareProps: ['persist.sys.aqara_ver'],
      giveBack: async () => { giveBackCalled = true; return { app: 'removed' as const, note: 'Glassworks is removed.' }; },
    };
    const s = new Session({
      recipe, frame,
      requestFel: () => new Promise(() => {}),
      asset: async () => new Uint8Array(0),
      hasAsset: async () => false,
      backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      devices: {
        knownFastboot: async () => undefined,
        requestFastboot: () => new Promise(() => {}),
        knownAdb: async () => undefined,
        requestAdb: async () => ({
          run: async (cmd: string) => {
            if (cmd === 'getprop persist.sys.aqara_ver') {
              if (!firstPropFailed) { firstPropFailed = true; throw new Error('adb timeout'); }
              return { out: '4.6.20\n', code: 0 };
            }
            if (cmd === 'getprop ro.build.display.id') return { out: 'AQARA_4.6.20_BUILD\n', code: 0 };
            return { out: '', code: 0 };
          },
          push: async () => {},
        }),
      },
    }, initial('undo'));

    await act(() => s.openUndo());
    await new Promise((r) => setTimeout(r));
    await act(() => s.undoContinue());
    await act(() => s.undoRemove());

    expect(firstPropFailed).toBe(true);
    expect(giveBackCalled).toBe(true);
    expect(s.store.state.undo.firmwareMismatch).toBeUndefined();
    expect(s.store.state.screen).toBe('connect');
    s.close();
  });

  it('keeps skipped after a boot check stop so Choose another backup -> Continue goes straight to Recovery, and clears it otherwise', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('keep-skip-after-boot-stop-db');
    const wrong = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x11);
    const right = await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x22);

    const uboot = new FakeUboot([
      ['boot', makeBoot(0x22)],
      ['vbmeta', new Uint8Array(4096)],
      ['bootloader', new Uint8Array(4096)],
      ['misc', new Uint8Array(4096)],
      ['super', 0x60000000],
    ]);
    const recipe = { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => false } };
    const frame = { ...s1PlusUi, recipe, wayBack: undefined };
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
        requestAdb: async () => { throw new Error('must not ask for ADB after skip'); },
      },
    }, initial('undo'));
    vi.spyOn(console, 'error').mockImplementation(() => {});

    await act(() => s.openUndo());
    expect(s.store.state.undo.selectedId).toBe(wrong.meta.id);
    await act(() => s.undoContinue());
    expect(s.store.state.screen).toBe('undo-remove');

    // "Skip and restore" -> Recovery -> boot mismatch
    await act(() => s.undoSkipRemove());
    expect(s.store.state.screen).toBe('connect');
    expect(s.store.state.undo.skipped).toBe(true);
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('error');
    expect(s.store.state.failure?.bootCheckStop?.kind).toBe('mismatch');

    // "Choose another backup" from the boot check stop keeps skipped: true
    await act(() => s.undo());
    expect(s.store.state.screen).toBe('undo');
    expect(s.store.state.undo.skipped).toBe(true);
    await act(() => s.undoSelectBrowser(right.meta.id));
    await act(() => s.undoContinue());
    // Goes straight to Connect (Recovery), NOT Remove Glassworks!
    expect(s.store.state.screen).toBe('connect');

    // Going back to Backup WITHOUT a bootCheckStop clears skipped as before
    await act(() => s.openUndo());
    expect(s.store.state.undo.skipped).toBe(false);
    await act(() => s.undoContinue());
    expect(s.store.state.screen).toBe('undo-remove');
    s.close();
  });
});
