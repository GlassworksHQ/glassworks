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

import { s1Plus as realS1Plus } from '@glassworks/aqara-s1-plus-installer';
import { dahuaVth5341g } from '@glassworks/dahua-vth5341g-installer';
import { shellyX1i } from '@glassworks/shelly-wall-display-x1i-installer';
import { shellyX2i } from '@glassworks/shelly-wall-display-x2i-installer';
import { shellyXl as realShellyXl } from '@glassworks/shelly-wall-display-xl-installer';
import { nspanel as realNspanel } from '@glassworks/sonoff-nspanel-pro-120-installer';
import { sonoffGen2 } from '@glassworks/sonoff-nspanel-pro-gen2-installer';
import { Fastboot } from '@glassworks/fastboot';
import { FelDevice } from '@glassworks/fel';
import { FakeBrom, FakeUboot, makeSpl } from '@glassworks/fel/fakes';
import { KILN } from '@glassworks/frames/kiln';
import { BackupRefused, BackupStore, backupFile, backupZip, wipeMessage, type BackupFile, type BackupMeta } from '@glassworks/kiln-core';
import { installFakeIdb } from '../../../packages/kiln-core/test/fakeIdb';
import { frame as s1PlusUi } from './s1-frame';
import { wizardDiagnostic } from '../src/report/sessionDiagnostic';
import { demoBootImage } from '../src/wizard/demo';
import { failureLog, registry } from '../src/wizard/registry';
import { Session } from '../src/wizard/session';
import { initial } from '../src/wizard/state';
import { Wizard } from '../src/wizard/Wizard';

// The boot images here hold no kernel that names itself: comparing it before the removal is undo-kernel.test.tsx's.
const withoutKernel = <R extends { backup: object }>(recipe: R): R => ({ ...recipe, backup: { ...recipe.backup, kernelLine: undefined } });
const s1Plus = withoutKernel(realS1Plus);
const shellyXl = withoutKernel(realShellyXl);
const nspanel = withoutKernel(realNspanel);

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});

let restoreIdb: (() => void) | undefined;
afterEach(() => {
  cleanup();
  registry.clear();
  try { localStorage.clear(); } catch { /* ignore when a test mocks throwing storage */ }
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

const BLK = 65_536;

/**
 * Multi-block (default 4 x 64 KiB = 256 KiB, or larger e.g. 20 blocks = 1.25 MiB) AOSP v2 boot image where:
 * - block 0..(totalBlocks-2) hold header + kernel (checked by compareBoot)
 * - second-to-last block ends with 24 KiB ramdisk (differs between stock and patched, ignored by compareBoot)
 * - last block holds 60 KiB DTB (checked by compareBoot)
 */
function makeMultiBlockBoot(kernelByte: number, ramdiskByte: number, dtbByte = kernelByte, totalBlocks = 4): Uint8Array {
  const b = new Uint8Array(totalBlocks * BLK);
  const dv = new DataView(b.buffer);
  b.set(new TextEncoder().encode('ANDROID!'), 0);
  const ramdiskSize = 24 * 1024;
  const dtbSize = 60 * 1024;
  const kernelSize = (totalBlocks - 2) * BLK + 32 * 1024;
  dv.setUint32(8, kernelSize, true);
  dv.setUint32(16, ramdiskSize, true);
  dv.setUint32(24, 0, true); // second_size
  dv.setUint32(36, 4096, true); // page_size
  dv.setUint32(40, 2, true); // header_version = 2
  dv.setUint32(1632, 0, true); // recovery_dtbo_size
  dv.setUint32(1648, dtbSize, true); // dtb_size
  // Distinct per-block kernel bytes across every kernel block
  for (let off = 4096; off < 4096 + kernelSize; off++) {
    b[off] = (kernelByte + Math.floor(off / BLK)) & 0xff;
  }
  b.fill(ramdiskByte, 4096 + kernelSize, 4096 + kernelSize + ramdiskSize);
  b.fill(dtbByte, 4096 + kernelSize + ramdiskSize, 4096 + kernelSize + ramdiskSize + dtbSize);
  return b;
}

function spliceHalfBoot(backup: Uint8Array, before: Uint8Array, blockIndex: number, tearByte = 0xee): Uint8Array {
  const out = before.slice();
  out.set(backup.subarray(0, blockIndex * BLK), 0);
  out.fill(tearByte, blockIndex * BLK, (blockIndex + 1) * BLK);
  return out;
}

async function saveCustomBootBackup(store: BackupStore, id: string, created: string, boot: Uint8Array, firmware?: string) {
  const parts: Record<string, Uint8Array> = {
    boot,
    vbmeta: new Uint8Array(4096).fill(0x5a),
    bootloader: new Uint8Array(4096).fill(0x5a),
  };
  const files = await Promise.all(Object.entries(parts).map(([p, d]) => backupFile(p, d)));
  const meta: BackupMeta = {
    id, created, bootWasPatched: false, ...(firmware ? { firmware } : {}),
    files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
  };
  await store.save(meta, files);
  return { meta, files };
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
  ])('%s recipe wires both backup.compareBoot and backup.isWholeBoot', (_id, recipe) => {
    expect(typeof recipe.backup.compareBoot).toBe('function');
    expect(typeof recipe.backup.isWholeBoot).toBe('function');
  });

  it('every registered wizard frame with restoreLoader sets both compareBoot and isWholeBoot', async () => {
    const withRestoreLoader: string[] = [];
    for (const [id, load] of Object.entries(KILN)) {
      const entry = await load();
      if (entry.kind !== 'wizard') continue;
      if (typeof entry.frame.recipe.restoreLoader === 'function') {
        withRestoreLoader.push(id);
        expect(typeof entry.frame.recipe.backup.compareBoot, `${id}: backup.compareBoot`).toBe('function');
        expect(typeof entry.frame.recipe.backup.isWholeBoot, `${id}: backup.isWholeBoot`).toBe('function');
      }
    }
    expect(withRestoreLoader.length).toBeGreaterThanOrEqual(5);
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
    await act(() => s.openUndo('factory'));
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
    expect(uboot.flashed).toEqual(['boot', 'vbmeta', 'bootloader', 'misc']);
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
    await act(() => s.openUndo('factory'));
    await act(() => s.undoContinue());
    await act(() => s.undoSkipRemove());

    await act(() => s.connectFel());
    expect(uboot.flashed).toEqual([]);
    expect(s.store.state.screen).toBe('error');
    expect(s.store.state.failure?.bootCheckStop?.kind).toBe('unreadable');
    // S1 has no flash temporary loader: recoveryOpen is true, loaderKept is undefined, Back button is hidden,
    // and copy says waiting in this tab (never promises survival across closing the page).
    expect(s.store.state.failure?.bootCheckStop?.loaderKept).toBeUndefined();
    expect(s.store.state.failure?.loaderKept).toBeUndefined();
    expect(s.store.state.failure?.recoveryOpen).toBe(true);
    expect(screen.getAllByText(/waiting in recovery mode in this tab, so its screen stays dark until the restore finishes or you restart it/).length).toBeGreaterThan(0);
    expect(screen.queryByText(/Choose another panel/)).toBeNull();
    expect(screen.getAllByText(/Kiln couldn't check whether this backup fits your panel\. That can happen if an earlier Undo stopped partway\./).length).toBeGreaterThan(0);
    expect(screen.getByRole('button', { name: 'Choose another backup' })).toBeTruthy();

    // Two-step "Restore this backup" proceeds directly on the kept-open recovery link (no second connectFel)
    fireEvent.click(screen.getByRole('button', { name: 'Restore this backup…' }));
    fireEvent.click(screen.getByRole('button', { name: 'Restore this backup' }));
    await vi.waitFor(() => expect(s.store.state.screen).toBe('done'));
    expect(uboot.flashed).toEqual(['boot', 'vbmeta', 'bootloader', 'misc']);
    s.close();
  });

  it('give back -> recovery boot mismatch on RAM-only FEL (no restart into Android) -> pick another backup -> keeps appsBack and restores without re-running Remove Glassworks', async () => {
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

    // First recovery attempt with newest (0x11) -> boot mismatch, nothing written, RAM-only FEL stayed in recovery (no Android restart)!
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('error');
    expect(uboot.flashed).toEqual([]);

    // Click "Choose another backup" -> panel did not restart into Android, so appsBack stays true and Connect can run directly.
    fireEvent.click(screen.getByRole('button', { name: 'Choose another backup' }));
    await vi.waitFor(() => expect(s.store.state.screen).toBe('undo'));
    await vi.waitFor(() => expect(s.store.state.undo.ready).toBe(true));
    expect(s.store.state.undo.appsBack).toBe(true);

    // Pick `right` (0x22) and click Continue -> goes straight to Connect (no second ADB giveBack on a panel still in recovery)!
    await act(() => s.undoSelectBrowser(right.meta.id));
    await act(() => s.undoContinue());
    expect(s.store.state.screen).toBe('connect');
    expect(giveBack).toHaveBeenCalledTimes(1);
    expect(requestAdb).toHaveBeenCalledTimes(1);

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
    await act(() => s.openUndo('factory'));
    await act(() => s.undoContinue());
    await act(() => s.undoSkipRemove());
    await act(() => s.connectFel());

    const mainBtn = screen.getByRole('button', { name: 'Choose another backup' });
    const anywayTrigger = screen.getByRole('button', { name: 'Restore this one anyway…' });
    // anywayTrigger must come AFTER mainBtn in DOM order
    expect(Boolean(mainBtn.compareDocumentPosition(anywayTrigger) & Node.DOCUMENT_POSITION_FOLLOWING)).toBe(true);
    s.close();
  });

  it.each([
    ['first', 0],
    ['middle', 1],
    ['last', 3],
  ] as const)('S1 fastboot: stop at %s block proves interrupted restore -> Continue -> Done clears localStorage record', async (_where, blockIdx) => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore(`recovery-interrupted-${blockIdx}-db`);
    const stockBoot = makeMultiBlockBoot(0x11, 0xaa);
    const installedBoot = makeMultiBlockBoot(0x11, 0xbb); // same kernel/dtb, patched ramdisk
    const b1 = await saveCustomBootBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', stockBoot);
    const b2 = await saveCustomBootBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', makeMultiBlockBoot(0x33, 0xaa));
    const halfBoot = spliceHalfBoot(stockBoot, installedBoot, blockIdx, 0xee);

    const uboot = new FakeUboot([
      ['boot', installedBoot.slice()],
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
          onProgress?.('write', (blockIdx + 1) * BLK - 1024, data.length);
          await origFlash('boot', halfBoot);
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

    // Attempt 1: cable slips mid-boot write; pre-write record is saved in localStorage
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('error');
    const key = 'kiln.interruptedRestore.aqara-s1-plus';
    expect(localStorage.getItem(key)).not.toBeNull();

    // User clicks Try again -> goes back to Connect with the same backup b1
    fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
    expect(s.store.state.screen).toBe('connect');

    // Attempt 2: block-hash proof recognizes this interrupted restore (unreadable on block 0, mismatch on middle/last)
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('error');
    expect(s.store.state.failure?.bootCheckStop?.interrupted).toBe(true);
    expect(s.store.state.failure?.bootCheckStop?.kind).toBe(blockIdx === 0 ? 'unreadable' : 'mismatch');
    expect(s.store.state.failure?.loaderKept).toBeUndefined();
    expect(s.store.state.failure?.recoveryOpen).toBe(true);
    expect(screen.getByRole('heading', { name: 'Your restore stopped partway' })).toBeTruthy();
    expect(screen.getAllByText(/waiting in recovery mode in this tab, so its screen stays dark until the restore finishes or you restart it/).length).toBeGreaterThan(0);
    expect(screen.queryByText(/Choose another panel/)).toBeNull();
    expect(screen.getAllByText(/Kiln was putting this backup back when it stopped, so your panel's software is half finished\. Continue with the same backup\./).length).toBeGreaterThan(0);
    const contBtn = screen.getByRole('button', { name: 'Continue this restore' });
    const otherBtn = screen.getByRole('button', { name: 'Choose another backup' });
    expect(contBtn.className).toContain('ember');
    expect(otherBtn.className).toContain('ghost');
    expect(screen.queryByRole('button', { name: 'Restore this one anyway…' })).toBeNull();

    // Clicking "Continue this restore" continues directly on the open recovery link and clears the record on Done
    fireEvent.click(contBtn);
    await vi.waitFor(() => expect(s.store.state.screen).toBe('done'));
    expect(uboot.flashed).toEqual(['boot', 'vbmeta', 'bootloader']);
    expect(localStorage.getItem(key)).toBeNull();

    // On middle-block case, also verify finished restore cleared the record for a subsequent mismatch with b2
    if (blockIdx === 1) {
      await act(() => s.openUndo());
      await act(() => s.undoSelectBrowser(b2.meta.id));
      await act(() => s.undoContinue());
      await act(() => s.undoSkipRemove());
      await act(() => s.connectFel());
      expect(s.store.state.screen).toBe('error');
      expect(s.store.state.failure?.bootCheckStop?.interrupted).toBeFalsy();
      expect(screen.getByRole('heading', { name: "This backup doesn't match your panel" })).toBeTruthy();
    }
    s.close();
  });

  it('survives a reload (new Session) and works with the same backup provided as a ZIP under a different id', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('recovery-reload-zip-db');
    const stockBoot = makeMultiBlockBoot(0x14, 0xaa);
    const installedBoot = makeMultiBlockBoot(0x14, 0xbb);
    const saved = await saveCustomBootBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', stockBoot);
    // Same boot bytes packaged as a ZIP with a DIFFERENT backup id
    const zipMeta: BackupMeta = { ...saved.meta, id: 's1-backup-20261225-090000' };
    const zipFile = await blobToJsdomFile(backupZip(zipMeta, saved.files), 's1-backup-20261225-090000.zip');
    const halfBoot = spliceHalfBoot(stockBoot, installedBoot, 1, 0xee);

    const uboot = new FakeUboot([
      ['boot', installedBoot.slice()],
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
          onProgress?.('write', BLK, data.length);
          await origFlash('boot', halfBoot);
          uboot.flashed.length = 0;
          throw new Error('transfer error: the device was disconnected');
        }
        return origFlash(part, data, onProgress);
      };
      return fb;
    };
    const recipe = { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => false } };
    const frame = { ...s1PlusUi, recipe };
    const makeSession = () => new Session({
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

    // Session 1: starts restore from browser backup and drops mid-write
    const s1 = makeSession();
    await s1.openUndo();
    await s1.undoContinue();
    await s1.undoSkipRemove();
    await s1.connectFel();
    expect(s1.store.state.screen).toBe('error');
    s1.close();

    // Reload: brand-new Session 2 picks the SAME backup bytes as a ZIP under a different id
    const s2 = makeSession();
    await s2.openUndo();
    await s2.undoFromFile(zipFile);
    await s2.undoContinue();
    await s2.undoSkipRemove();
    await s2.connectFel();
    expect(s2.store.state.screen).toBe('error');
    expect(s2.store.state.failure?.bootCheckStop?.interrupted).toBe(true);
    expect(s2.store.state.failure?.title).toBe('Your restore stopped partway');

    await s2.undoRestoreAnyway();
    expect(s2.store.state.screen).toBe('done');
    expect(localStorage.getItem('kiln.interruptedRestore.aqara-s1-plus')).toBeNull();
    s2.close();
  });

  it('another panel of the same model with different firmware plugged in after a stop gets the normal mismatch page', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('recovery-other-panel-db');
    // 20 blocks: far more than the torn spot may be, as on real panels
    const stockBoot = makeMultiBlockBoot(0x16, 0xaa, 0x16, 20);
    const panelABoot = makeMultiBlockBoot(0x16, 0xbb, 0x16, 20);
    const panelBBoot = makeMultiBlockBoot(0x44, 0xcc, 0x44, 20); // another S1 running different firmware
    await saveCustomBootBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', stockBoot);
    const halfPanelA = spliceHalfBoot(stockBoot, panelABoot, 5, 0xee);

    let activeBoot = panelABoot.slice();
    let dropFirstWrite = true;
    const makeFb = () => {
      const uboot = new FakeUboot([
        ['boot', activeBoot],
        ['vbmeta', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);
      const fb = new Fastboot(uboot);
      const origFlash = fb.flashVerified.bind(fb);
      fb.flashVerified = async (part, data, onProgress) => {
        if (dropFirstWrite && part === 'boot') {
          dropFirstWrite = false;
          onProgress?.('write', BLK, data.length);
          activeBoot = halfPanelA.slice();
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
    await act(() => s.openUndo('factory'));
    await act(() => s.undoContinue());
    await act(() => s.undoSkipRemove());
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('error');

    // Plug in Panel B (different firmware, untouched) -> normal mismatch page, NOT interrupted!
    activeBoot = panelBBoot.slice();
    s.retryConnection();
    await act(() => s.connectFel());
    expect(s.store.state.screen).toBe('error');
    expect(s.store.state.failure?.bootCheckStop?.kind).toBe('mismatch');
    expect(s.store.state.failure?.bootCheckStop?.interrupted).toBeFalsy();
    expect(screen.getByRole('heading', { name: "This backup doesn't match your panel" })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Restore this one anyway…' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Continue this restore' })).toBeNull();
    s.close();
  });

  it.each([
    ['earlier with torn block', 'earlier-torn'],
    ['earlier with zero torn blocks', 'earlier-zero'],
    ['later than first stop', 'later'],
  ] as const)('a second stop after Continue (%s) proves interrupted again and finishes cleanly', async (_label, mode) => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore(`recovery-second-stop-${mode}-db`);
    const stockBoot = makeMultiBlockBoot(0x18, 0xaa);
    const installedBoot = makeMultiBlockBoot(0x18, 0xbb);
    await saveCustomBootBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', stockBoot);

    const stop1 = spliceHalfBoot(stockBoot, installedBoot, 2, 0xd1); // first stop at block 2
    const stop2 = mode === 'earlier-torn'
      ? spliceHalfBoot(stockBoot, stop1, 1, 0xd2) // earlier stop at block 1 (block 2 keeps 0xd1)
      : mode === 'earlier-zero'
        ? stop1.slice() // earlier stop with 0 torn blocks (identical bytes to stop1)
        : spliceHalfBoot(stockBoot, stop1, 3, 0xd3); // later stop at block 3
    const scriptedStops: (Uint8Array | null)[] = [stop1, stop2, null];

    let activeBoot = installedBoot.slice();
    let lastFlashed: string[] = [];
    const makeFb = () => {
      const uboot = new FakeUboot([
        ['boot', activeBoot],
        ['vbmeta', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);
      const fb = new Fastboot(uboot);
      const origFlash = fb.flashVerified.bind(fb);
      fb.flashVerified = async (part, data, onProgress) => {
        if (part === 'boot') {
          const next = scriptedStops.shift();
          if (next) {
            onProgress?.('write', BLK, data.length);
            activeBoot = next.slice();
            throw new Error('transfer error: the device was disconnected');
          }
        }
        const r = await origFlash(part, data, onProgress);
        lastFlashed = [...uboot.flashed];
        return r;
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

    await s.openUndo();
    await s.undoContinue();
    await s.undoSkipRemove();

    // Stop 1 -> retry -> proven interrupted -> Continue -> Stop 2 -> retry -> proven interrupted -> Continue -> Done
    await s.connectFel();
    expect(s.store.state.screen).toBe('error');

    s.retryConnection();
    await s.connectFel();
    expect(s.store.state.screen).toBe('error');
    expect(s.store.state.failure?.bootCheckStop?.interrupted).toBe(true);
    await s.undoRestoreAnyway();
    expect(s.store.state.screen).toBe('error');

    s.retryConnection();
    await s.connectFel();
    expect(s.store.state.screen).toBe('error');
    expect(s.store.state.failure?.bootCheckStop?.interrupted).toBe(true);
    await s.undoRestoreAnyway();
    expect(s.store.state.screen).toBe('done');
    expect(lastFlashed).toEqual(['boot', 'vbmeta', 'bootloader']);
    expect(localStorage.getItem('kiln.interruptedRestore.aqara-s1-plus')).toBeNull();
    s.close();
  });

  it('when localStorage throws, the restore still runs, Continue works in the same tab, and the record never enters logs or diagnostics', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('recovery-throwing-ls-db');
    const stockBoot = makeMultiBlockBoot(0x1a, 0xaa);
    const installedBoot = makeMultiBlockBoot(0x1a, 0xbb);
    const saved = await saveCustomBootBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', stockBoot);
    const bootSha = saved.meta.files.find((f) => f.part === 'boot')?.sha256 ?? '';
    const halfBoot = spliceHalfBoot(stockBoot, installedBoot, 1, 0xee);

    const throwingStorage: Pick<Storage, 'getItem' | 'setItem' | 'removeItem'> = {
      getItem: () => { throw new DOMException('storage blocked', 'SecurityError'); },
      setItem: () => { throw new DOMException('storage blocked', 'SecurityError'); },
      removeItem: () => { throw new DOMException('storage blocked', 'SecurityError'); },
    };

    const uboot = new FakeUboot([
      ['boot', installedBoot.slice()],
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
          onProgress?.('write', BLK, data.length);
          await origFlash('boot', halfBoot);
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
      interruptedStorage: throwingStorage,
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
    registry.set({ name: frame.name, base: '/aqara-s1-plus', frame, session: s });
    vi.spyOn(console, 'error').mockImplementation(() => {});

    await s.openUndo();
    await s.undoContinue();
    await s.undoSkipRemove();

    // Restore runs despite throwing localStorage, then disconnects mid-write
    await s.connectFel();
    expect(s.store.state.screen).toBe('error');

    // Leave error screen so registry captures lastFailure, then verify logs and diagnostics contain NO record data
    s.retryConnection();
    const firstFailure = registry.lastFailure();
    expect(firstFailure).toBeDefined();
    if (firstFailure) {
      const text = failureLog(firstFailure);
      expect(text).not.toContain(bootSha);
      expect(text).not.toContain('kiln.interruptedRestore');
      expect(text).not.toContain('backupBootSha256');
    }

    // Retry in same tab -> in-memory fallback proves interrupted!
    await s.connectFel();
    expect(s.store.state.screen).toBe('error');
    expect(s.store.state.failure?.bootCheckStop?.interrupted).toBe(true);
    const diag = wizardDiagnostic(s.store.state);
    expect(diag === undefined || !String(diag).includes(bootSha)).toBe(true);
    expect(s.store.state.log.join('\n')).not.toContain(bootSha);
    expect(s.store.state.log.join('\n')).not.toContain('kiln.interruptedRestore');

    // Continue directly on the open link -> Done
    await s.undoRestoreAnyway();
    const secondFailure = registry.lastFailure();
    if (secondFailure) {
      const text = failureLog(secondFailure);
      expect(text).not.toContain(bootSha);
      expect(text).not.toContain('kiln.interruptedRestore');
      expect(text).not.toContain('backupBootSha256');
    }
    expect(s.store.state.screen).toBe('done');
    expect(uboot.flashed).toEqual(['boot', 'vbmeta', 'bootloader']);
    s.close();
  });

  it('the stored localStorage record hashes never appear in the failure log or diagnostic report', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('recovery-no-log-leak-db');
    const stockBoot = makeMultiBlockBoot(0x1c, 0xaa);
    const installedBoot = makeMultiBlockBoot(0x1c, 0xbb);
    await saveCustomBootBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', stockBoot);
    const halfBoot = spliceHalfBoot(stockBoot, installedBoot, 1, 0xee);

    const uboot = new FakeUboot([
      ['boot', installedBoot.slice()],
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
          onProgress?.('write', BLK, data.length);
          await origFlash('boot', halfBoot);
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
    registry.set({ name: frame.name, base: '/aqara-s1-plus', frame, session: s });
    vi.spyOn(console, 'error').mockImplementation(() => {});

    await s.openUndo();
    await s.undoContinue();
    await s.undoSkipRemove();
    await s.connectFel();

    const raw = localStorage.getItem('kiln.interruptedRestore.aqara-s1-plus');
    expect(raw).not.toBeNull();
    const record = JSON.parse(raw ?? '{}') as { backupBootSha256: string; before: string[] };

    s.retryConnection();
    await s.connectFel();
    expect(s.store.state.failure?.bootCheckStop?.interrupted).toBe(true);
    const diag = wizardDiagnostic(s.store.state);
    const interruptedLog = s.store.state.log.join('\n');
    const interruptedFailure = s.store.state.failure;
    // Leave error screen via Choose another backup so registry captures lastFailure without finishing to Done
    await s.undo();

    const last = registry.lastFailure();
    expect(last).toBeDefined();
    if (!last) throw new Error('expected lastFailure');
    const combined = `${failureLog(last)}\n${interruptedLog}\n${interruptedFailure?.raw ?? ''}\n${String(diag ?? '')}`;
    expect(combined).not.toContain(record.backupBootSha256);
    expect(combined).not.toContain('kiln.interruptedRestore');
    for (const h of record.before) {
      expect(combined).not.toContain(h);
    }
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

    // Start restore and drop mid-boot write so the pre-write block-hash record is saved for ZIP A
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

  it('review fixes: closed session never stores openLink (while running writes finish), WipeRefused keeps openLink, USB read error says reconnect, PendingReset never claims putBack, dropOpenLink awaits close, undoFromBrowser clears bootOverride', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('review-fixes-4567-db');
    await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x22);
    vi.spyOn(console, 'error').mockImplementation(() => {});

    // Point 4a: session closed during a MATCHING boot check -> stops before first write inside loader-recovery block,
    // puts loader back, flashes NOTHING, closes fb, and never stores openLink
    {
      let fbClosed = 0;
      let loaderRestored = 0;
      let releaseRead!: () => void;
      const uboot = new FakeUboot([
        ['boot', makeBoot(0x22)], // matches backup!
        ['vbmeta', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);
      const fb = new Fastboot(uboot);
      const origRead = fb.readPartition.bind(fb);
      fb.readPartition = async (part, on) => {
        if (part === 'boot') await new Promise<void>((r) => { releaseRead = r; });
        return origRead(part, on);
      };
      const fbWithClose = Object.assign(fb, { close: async () => { fbClosed++; } });
      const recipe = {
        ...s1Plus,
        backup: { ...s1Plus.backup, isPatched: async () => false },
        restoreLoader: async () => { loaderRestored++; },
      };
      const frame = { ...s1PlusUi, recipe };
      const s = new Session({
        recipe, frame,
        requestFel: async () => new FelDevice(new FakeBrom()),
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: async () => {},
        devices: {
          knownFastboot: async () => fbWithClose,
          requestFastboot: async () => fbWithClose,
          knownAdb: async () => undefined,
          requestAdb: async () => { throw new Error('unused'); },
        },
      }, initial('undo'));
      await s.openUndo();
      await s.undoContinue();
      await s.undoSkipRemove();
      const pending = s.connectFel();
      await vi.waitFor(() => expect(releaseRead).toBeTypeOf('function'));
      s.close();
      releaseRead();
      await pending;
      expect(uboot.flashed).toEqual([]);
      expect(loaderRestored).toBe(1);
      expect(fbClosed).toBe(1);
      expect((s as unknown as { openLink?: unknown }).openLink).toBeUndefined();
    }

    // Point 4a-install: session closed during Install between backup and first write -> puts loader back and flashes NOTHING
    {
      let fbClosed = 0;
      let loaderRestored = 0;
      let releasePatch!: () => void;
      const uboot = new FakeUboot([
        ['boot', makeBoot(0x22)],
        ['vbmeta', new Uint8Array(4096).fill(0x5a)],
        ['vbmeta_system', new Uint8Array(4096)],
        ['vbmeta_vendor', new Uint8Array(4096)],
        ['dtbo', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['recovery', new Uint8Array(4096)],
        ['env', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096).fill(0x5a)],
        ['super', 0x60000000],
      ]);
      const fb = Object.assign(new Fastboot(uboot), { close: async () => { fbClosed++; } });
      const recipe: typeof s1Plus = {
        ...s1Plus,
        checkLayout: async () => 'layout ok',
        backup: { ...s1Plus.backup, isPatched: async () => false },
        patchBoot: async () => {
          await new Promise<void>((r) => { releasePatch = r; });
          return makeBoot(0x33);
        },
        writesBeforeBoot: async () => [],
        restoreLoader: async () => { loaderRestored++; },
      };
      const frame = { ...s1PlusUi, recipe };
      const s = new Session({
        recipe, frame,
        requestFel: async () => new FelDevice(new FakeBrom()),
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: async () => {},
        devices: {
          knownFastboot: async () => fb,
          requestFastboot: async () => fb,
          knownAdb: async () => undefined,
          requestAdb: async () => { throw new Error('unused'); },
        },
      }, initial('install'));
      const pending = s.connectFel();
      await vi.waitFor(() => expect(releasePatch).toBeTypeOf('function'));
      s.close();
      releasePatch();
      await pending;
      expect(uboot.flashed).toEqual([]);
      expect(loaderRestored).toBe(1);
      expect(fbClosed).toBe(1);
    }

    // Point 4b: session closed while a write is already running -> write finishes to completion (never aborted)
    {
      let releaseFlash!: () => void;
      const uboot = new FakeUboot([
        ['boot', makeBoot(0x22)],
        ['vbmeta', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);
      const fb = new Fastboot(uboot);
      const origFlash = fb.flashVerified.bind(fb);
      fb.flashVerified = async (part, data, on) => {
        if (part === 'boot') await new Promise<void>((r) => { releaseFlash = r; });
        return origFlash(part, data, on);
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
        sleep: async () => {},
        devices: {
          knownFastboot: async () => fb,
          requestFastboot: async () => fb,
          knownAdb: async () => undefined,
          requestAdb: async () => { throw new Error('unused'); },
        },
      }, initial('undo'));
      await s.openUndo();
      await s.undoContinue();
      await s.undoSkipRemove();
      const pending = s.connectFel();
      await vi.waitFor(() => expect(releaseFlash).toBeTypeOf('function'));
      s.close();
      releaseFlash();
      await pending;
      expect(uboot.flashed).toEqual(['boot', 'vbmeta', 'bootloader']);
    }

    // Point 5a & 6: WipeRefused when loader was kept keeps openLink; dropOpenLink awaits slow close before claiming new link while picker stays synchronous inside click
    {
      let resolveClose!: () => void;
      let closeResolved = false;
      const uboot = new FakeUboot([
        ['boot', new Uint8Array(64 << 10)], // broken boot (not whole)
        ['vbmeta', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);
      uboot.data('misc').set(new TextEncoder().encode('bootonce-bootloader'), 0);
      const fb = Object.assign(new Fastboot(uboot), {
        close: () => new Promise<void>((r) => {
          resolveClose = () => { closeResolved = true; r(); };
        }),
      });
      const recipe = {
        ...s1Plus,
        backup: { ...s1Plus.backup, isPatched: async () => false, isWholeBoot: () => false },
        restoreLoader: async () => { throw new Error('must not restore loader on broken boot'); },
      };
      const frame = { ...s1PlusUi, recipe };
      const events: string[] = [];
      let felCount = 0;
      const s = new Session({
        recipe, frame,
        requestFel: (beforeOpen) => {
          felCount++;
          events.push(`picker-sync:${felCount}`);
          return (async () => {
            if (felCount === 2) {
              expect(closeResolved).toBe(false); // picker opened synchronously BEFORE slow close finished
              await beforeOpen?.();
              events.push(`claimed-after-close:${closeResolved}`);
            }
            const fel = new FelDevice(new FakeBrom());
            Object.defineProperty(fel, 'hadTemporaryLoader', { value: true });
            return fel;
          })();
        },
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: async () => {},
        devices: {
          knownFastboot: async () => fb,
          requestFastboot: async () => fb,
          knownAdb: async () => undefined,
          requestAdb: async () => { throw new Error('unused'); },
        },
      }, initial('undo'));
      await s.openUndo();
      s.store.dispatch({ type: 'undo', patch: { depth: 'factory' } });
      await s.undoContinue();
      await s.undoSkipRemove();
      await s.connectFel();
      expect(s.store.state.screen).toBe('error');
      expect(s.store.state.failure?.loaderKept).toBe(true);
      expect(s.store.state.failure?.happened).toContain('screen stays dark until the restore is finished');
      expect((s as unknown as { openLink?: unknown }).openLink).toBeDefined();

      // Point 6: retryConnection + connectFel starts slow close, opens picker synchronously, and awaits close before claiming
      s.retryConnection();
      const secondRun = s.connectFel();
      expect(events).toEqual(['picker-sync:1', 'picker-sync:2']);
      expect(closeResolved).toBe(false);
      resolveClose();
      await secondRun;
      expect(events).toContain('claimed-after-close:true');
      s.close();
    }

    // Point 5b: USB read error while loader was kept closes fb, does not keep openLink, and says to reconnect
    {
      let fbClosed = 0;
      const uboot = new FakeUboot([
        ['boot', new Uint8Array(64 << 10)],
        ['vbmeta', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);
      const fb = Object.assign(new Fastboot(uboot), {
        close: async () => { fbClosed++; },
      });
      fb.readPartition = async () => { throw new Error('transfer error: disconnected'); };
      const recipe = {
        ...s1Plus,
        backup: { ...s1Plus.backup, isPatched: async () => false },
        restoreLoader: async () => { throw new Error('must not restore loader on read error'); },
      };
      const frame = { ...s1PlusUi, recipe };
      const s = new Session({
        recipe, frame,
        requestFel: async () => {
          const fel = new FelDevice(new FakeBrom());
          Object.defineProperty(fel, 'hadTemporaryLoader', { value: true });
          return fel;
        },
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: async () => {},
        devices: {
          knownFastboot: async () => fb,
          requestFastboot: async () => fb,
          knownAdb: async () => undefined,
          requestAdb: async () => { throw new Error('unused'); },
        },
      }, initial('undo'));
      await s.openUndo();
      await s.undoContinue();
      await s.undoSkipRemove();
      await s.connectFel();
      expect(s.store.state.screen).toBe('error');
      expect(fbClosed).toBe(1);
      expect((s as unknown as { openLink?: unknown }).openLink).toBeUndefined();
      expect(s.store.state.failure?.loaderKept).toBe(true);
      expect(s.store.state.failure?.fix).toContain('Reconnect');
      s.close();
    }

    // Point 5c: PendingReset with temporary loader in place never claims loader was put back
    {
      const uboot = new FakeUboot([
        ['boot', makeBoot(0x22)],
        ['vbmeta', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);
      uboot.data('misc').set(wipeMessage(), 0);
      const recipe = {
        ...s1Plus,
        backup: { ...s1Plus.backup, isPatched: async () => false },
        restoreLoader: async () => { throw new Error('must not restore loader on PendingReset'); },
      };
      const frame = { ...s1PlusUi, recipe };
      const s = new Session({
        recipe, frame,
        requestFel: async () => {
          const fel = new FelDevice(new FakeBrom());
          Object.defineProperty(fel, 'hadTemporaryLoader', { value: true });
          return fel;
        },
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: async () => {},
        devices: {
          knownFastboot: async () => new Fastboot(uboot),
          requestFastboot: async () => new Fastboot(uboot),
          knownAdb: async () => undefined,
          requestAdb: async () => { throw new Error('unused'); },
        },
      }, initial('undo'));
      await s.openUndo();
      await s.undoContinue();
      await s.undoSkipRemove();
      await s.connectFel();
      expect(s.store.state.screen).toBe('error');
      expect(s.store.state.putBack).toBe(false);
      expect(s.store.state.failure?.pendingReset?.kind).toBe('own-wipe');
      expect(s.store.state.failure?.body).not.toMatch(/undid the one change|restored.*original loader/i);
      s.close();
    }

    // Point 7: undoFromBrowser clears bootOverride
    {
      const recipe = { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => false } };
      const frame = { ...s1PlusUi, recipe };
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
          requestAdb: () => new Promise(() => {}),
        },
      }, initial('undo'));
      await s.openUndo();
      (s as unknown as { bootOverride?: unknown }).bootOverride = { kind: 'mismatch', backupId: 'x', installedSha256: '00'.repeat(32) };
      await s.undoFromBrowser();
      expect((s as unknown as { bootOverride?: unknown }).bootOverride).toBeUndefined();
      s.close();
    }
  });

  it('Undo shows the unconfirmed-loader failure screen when restoreLoader throws', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('undo-unconfirmed-loader-db');
    await saveBackup(store, 's1-backup-20261201-120000', '2026-12-01T12:00:00Z', 0x11, '4.5.80');

    let fbClosed = 0;
    const uboot = new FakeUboot([
      ['boot', makeBoot(0x22)],
      ['vbmeta', new Uint8Array(4096)],
      ['bootloader', new Uint8Array(4096)],
      ['misc', new Uint8Array(4096)],
      ['super', 0x60000000],
    ]);
    const fb = Object.assign(new Fastboot(uboot), { close: async () => { fbClosed++; } });
    const recipe = {
      ...s1Plus,
      backup: { ...s1Plus.backup, isPatched: async () => false },
      restoreLoader: async () => { throw new Error('usb write stalled'); },
    };
    const frame = { ...s1PlusUi, recipe };
    const s = new Session({
      recipe, frame,
      requestFel: async () => new FelDevice(new FakeBrom()),
      asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
      hasAsset: async () => true,
      backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      sleep: async () => {},
      devices: {
        knownFastboot: async () => fb,
        requestFastboot: async () => fb,
        knownAdb: async () => undefined,
        requestAdb: async () => { throw new Error('unused'); },
      },
    }, initial('undo'));

    render(<Wizard session={s} frame={frame} base="/aqara-s1-plus" />);
    await act(() => s.openUndo('factory'));
    await act(() => s.undoContinue());
    await act(() => s.undoSkipRemove());
    await act(() => s.connectFel());

    expect(s.store.state.screen).toBe('error');
    expect(s.store.state.changed).toBe('written');
    expect(s.store.state.failure?.wrote).toBe(true);
    expect(s.store.state.failure?.title).toBe('Check your panel’s recovery options');
    expect(s.store.state.failure?.happened).toBe('Kiln couldn’t confirm that the original loader was restored.');
    expect(s.store.state.failure?.fix).toBe('Put your panel back in recovery mode and use Undo with your saved backup (in this browser or your backup ZIP).');
    expect(fbClosed).toBe(1);
    expect((s as unknown as { openLink?: unknown }).openLink).toBeUndefined();
    expect(screen.getByRole('button', { name: 'Undo install' })).toBeTruthy();
    expect(screen.queryByRole('link', { name: 'Choose another panel' })).toBeNull();
    s.close();
  });

  it('closed session during Install finishes a running write without calling waitForPanel or leaking USB/ADB handles', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('closed-install-db');

    // 1. Close session while boot is being written: write still finishes, fb closes, waitForPanel/connectAdb never runs.
    {
      const bootImg = makeBoot(0x11);
      const uboot = new FakeUboot([
        ['boot', bootImg.slice()],
        ['vbmeta', new Uint8Array(4096)],
        ['vbmeta_system', new Uint8Array(4096)],
        ['vbmeta_vendor', new Uint8Array(4096)],
        ['dtbo', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['recovery', new Uint8Array(4096)],
        ['env', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);
      let fbClosed = 0;
      const fb = Object.assign(new Fastboot(uboot), { close: async () => { fbClosed++; } });
      const origFlash = fb.flashVerified.bind(fb);
      let s!: Session;
      fb.flashVerified = async (part, data, on) => {
        if (part === 'boot') s.close();
        return origFlash(part, data, on);
      };
      const knownAdb = vi.fn(async () => undefined);
      const requestAdb = vi.fn(async () => { throw new Error('must not open ADB picker on closed session'); });
      const patchedBoot = bootImg.slice();
      patchedBoot[600] = 0x99;
      const recipe = {
        ...s1Plus,
        checkLayout: async () => 'layout ok',
        backup: { ...s1Plus.backup, isPatched: async () => false },
        patchBoot: async () => patchedBoot,
        writesBeforeBoot: async () => [],
      };
      const frame = { ...s1PlusUi, recipe };
      s = new Session({
        recipe, frame,
        requestFel: async () => new FelDevice(new FakeBrom()),
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: async () => {},
        devices: {
          knownFastboot: async () => fb,
          requestFastboot: async () => fb,
          knownAdb,
          requestAdb,
        },
      }, initial('install'));

      await s.connectFel();
      expect(uboot.flashed).toContain('boot');
      expect(uboot.rebooted).toBe(true);
      expect(fbClosed).toBe(1);
      expect(knownAdb).not.toHaveBeenCalled();
      expect(requestAdb).not.toHaveBeenCalled();
    }

    // 2. Close session between bootFromFel and connectFastboot: never calls knownFastboot/requestFastboot.
    {
      const knownFastboot = vi.fn(async () => undefined);
      const requestFastboot = vi.fn(async () => { throw new Error('must not open fastboot picker on closed session'); });
      let s!: Session;
      const recipe = {
        ...s1Plus,
        fel: {
          ...s1Plus.fel,
          boot: async () => { s.close(); },
        },
      };
      const frame = { ...s1PlusUi, recipe };
      s = new Session({
        recipe, frame,
        requestFel: async () => new FelDevice(new FakeBrom()),
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: async () => {},
        devices: {
          knownFastboot,
          requestFastboot,
          knownAdb: async () => undefined,
          requestAdb: async () => { throw new Error('unused'); },
        },
      }, initial('install'));

      await s.connectFel();
      expect(knownFastboot).not.toHaveBeenCalled();
      expect(requestFastboot).not.toHaveBeenCalled();
    }

    // 3. Close session while waitForPanel is awaiting connectAdb: closes the newly opened panel and never advances setup.
    {
      const bootImg = makeBoot(0x11);
      const uboot = new FakeUboot([
        ['boot', bootImg.slice()],
        ['vbmeta', new Uint8Array(4096)],
        ['vbmeta_system', new Uint8Array(4096)],
        ['vbmeta_vendor', new Uint8Array(4096)],
        ['dtbo', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['recovery', new Uint8Array(4096)],
        ['env', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);
      let resolveAdb!: (p: { run: () => Promise<{ out: string; code: number }>; push: () => Promise<void>; close: () => Promise<void> }) => void;
      const adbPending = new Promise<{ run: () => Promise<{ out: string; code: number }>; push: () => Promise<void>; close: () => Promise<void> }>((r) => { resolveAdb = r; });
      const panelClosed = vi.fn(async () => {});
      let adbRequested = false;
      const patchedBoot = bootImg.slice();
      patchedBoot[600] = 0x99;
      const recipe = {
        ...s1Plus,
        checkLayout: async () => 'layout ok',
        backup: { ...s1Plus.backup, isPatched: async () => false },
        patchBoot: async () => patchedBoot,
        writesBeforeBoot: async () => [],
      };
      const frame = { ...s1PlusUi, recipe };
      const s = new Session({
        recipe, frame,
        requestFel: async () => new FelDevice(new FakeBrom()),
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: async () => {},
        devices: {
          knownFastboot: async () => new Fastboot(uboot),
          requestFastboot: async () => new Fastboot(uboot),
          knownAdb: async () => { adbRequested = true; return adbPending; },
          requestAdb: async () => { throw new Error('unused'); },
        },
      }, initial('install'));

      await s.connectFel();
      await vi.waitFor(() => expect(adbRequested).toBe(true));
      s.close();
      resolveAdb({ run: async () => ({ out: '1\n', code: 0 }), push: async () => {}, close: panelClosed });
      await vi.waitFor(() => expect(panelClosed).toHaveBeenCalledTimes(1));
      expect(s.store.state.setup.phase).toBe('waiting');
    }

    // 4. Close session while awaiting keyReady -> bootFromFel never runs and fel is closed.
    {
      let resolveKey!: (k: { publicKey: string }) => void;
      const keyPending = new Promise<{ publicKey: string }>((r) => { resolveKey = r; });
      const bootSpy = vi.fn(async () => {});
      const checkChipSpy = vi.fn(async () => 'ok');
      const felClosed = vi.fn(async () => {});
      const fel = Object.assign(new FelDevice(new FakeBrom()), { close: felClosed });
      const recipe = {
        ...s1Plus,
        fel: { ...s1Plus.fel, checkChip: checkChipSpy, boot: bootSpy },
      };
      const frame = { ...s1PlusUi, recipe };
      const s = new Session({
        recipe, frame,
        requestFel: async () => fel,
        asset: async () => new Uint8Array(4096),
        hasAsset: async () => false,
        backups: store,
        loadKey: () => keyPending as never,
        sleep: async () => {},
        devices: {
          knownFastboot: async () => undefined,
          requestFastboot: async () => { throw new Error('unused'); },
          knownAdb: async () => undefined,
          requestAdb: async () => { throw new Error('unused'); },
        },
      }, initial('install'));

      const run = s.connectFel();
      await new Promise((r) => setTimeout(r));
      s.close();
      resolveKey({ publicKey: 'QAAAA test@example' });
      await run;
      expect(checkChipSpy).not.toHaveBeenCalled();
      expect(bootSpy).not.toHaveBeenCalled();
      expect(felClosed).toHaveBeenCalled();
    }

    // 5. Close session before requestFel picker rejects -> never calls fail() into closed session.
    {
      let rejectPick!: (e: unknown) => void;
      const pickPending = new Promise<never>((_, rej) => { rejectPick = rej; });
      const frame = { ...s1PlusUi, recipe: s1Plus };
      const s = new Session({
        recipe: s1Plus, frame,
        requestFel: () => pickPending,
        asset: async () => new Uint8Array(0),
        hasAsset: async () => false,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: async () => {},
        devices: {
          knownFastboot: async () => undefined,
          requestFastboot: async () => { throw new Error('unused'); },
          knownAdb: async () => undefined,
          requestAdb: async () => { throw new Error('unused'); },
        },
      }, initial('install'));

      const run = s.connectFel();
      s.close();
      rejectPick(new DOMException('No device selected', 'NotFoundError'));
      await run;
      expect(s.store.state.screen).toBe('connect');
      expect(s.store.state.failure).toBeUndefined();
    }

    // 6. Close session during restore(): write still finishes, interrupted record clears, no progress/done dispatched, fb closes.
    {
      const restoreStore = new BackupStore('closed-restore-success-db');
      await saveBackup(restoreStore, 's1-backup-20261201-120000', '2026-12-01T12:00:00Z', 0x11, '4.5.80');
      const bootImg = makeBoot(0x11);
      const uboot = new FakeUboot([
        ['boot', bootImg.slice()],
        ['vbmeta', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);
      const storageMap = new Map<string, string>();
      const interruptedStorage = {
        getItem: (k: string) => storageMap.get(k) ?? null,
        setItem: (k: string, v: string) => { storageMap.set(k, v); },
        removeItem: (k: string) => { storageMap.delete(k); },
      };
      let fbClosed = 0;
      const fb = Object.assign(new Fastboot(uboot), { close: async () => { fbClosed++; } });
      const origFlash = fb.flashVerified.bind(fb);
      let s!: Session;
      let dispatchesAfterClose = 0;
      fb.flashVerified = async (part, data, on) => {
        if (part === 'boot') {
          s.close();
          s.store.subscribe(() => { dispatchesAfterClose++; });
        }
        return origFlash(part, data, on);
      };
      const recipe = {
        ...s1Plus,
        backup: { ...s1Plus.backup, isPatched: async () => false },
      };
      const frame = { ...s1PlusUi, recipe };
      s = new Session({
        recipe, frame,
        requestFel: async () => new FelDevice(new FakeBrom()),
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: restoreStore,
        interruptedStorage,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: async () => {},
        devices: {
          knownFastboot: async () => fb,
          requestFastboot: async () => fb,
          knownAdb: async () => undefined,
          requestAdb: async () => { throw new Error('unused'); },
        },
      }, initial('undo'));

      await s.openUndo();
      await s.undoContinue();
      await s.undoSkipRemove();
      await s.connectFel();
      expect(uboot.flashed).toContain('boot');
      expect(uboot.rebooted).toBe(true);
      expect(storageMap.size).toBe(0);
      expect(fbClosed).toBe(1);
      expect(s.store.state.screen).toBe('firing');
      expect(s.store.state.done).toBeUndefined();
      expect(dispatchesAfterClose).toBe(0);
    }
  });

  it('boot stop copy after Remove Glassworks, skipped removal, retry after removal, disabled outcome, and inRecovery put-back vs kept', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('boot-stop-after-remove-db');
    await saveBackup(store, 's1-backup-20261201-120000', '2026-12-01T12:00:00Z', 0x11);
    const wrong2 = await saveBackup(store, 's1-backup-20261202-120000', '2026-12-02T12:00:00Z', 0x33);

    const makePanel = () => ({
      run: vi.fn(async () => ({ out: '4.6.20\n', code: 0 })),
      push: vi.fn(async () => {}),
      close: vi.fn(async () => {}),
    });

    // 1. Real order: Remove Glassworks (removed, inRecovery: true) -> Loader -> mismatch (loader put back & restarted)
    //    -> appsBack & inRecovery cleared -> Choose another backup -> unprovision runs again before boot is written!
    {
      const right = await saveBackup(store, 's1-backup-20261203-120000', '2026-12-03T12:00:00Z', 0x22);
      const uboot = new FakeUboot([
        ['boot', makeBoot(0x22)],
        ['vbmeta', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);
      let loaderRestored = 0;
      const recipe = {
        ...s1Plus,
        backup: { ...s1Plus.backup, isPatched: async () => false },
        restoreLoader: async () => { loaderRestored++; },
      };
      const giveBack = vi.fn(async () => ({ app: 'removed' as const, inRecovery: true, note: 'Glassworks is removed and the panel is restarting into recovery mode.' }));
      const frame = { ...s1PlusUi, recipe, giveBack };
      const s = new Session({
        recipe, frame,
        requestFel: async () => new FelDevice(new FakeBrom()),
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: async () => {},
        devices: {
          knownFastboot: async () => new Fastboot(uboot),
          requestFastboot: async () => new Fastboot(uboot),
          knownAdb: async () => undefined,
          requestAdb: async () => makePanel(),
        },
      }, initial('undo'));

      render(<Wizard session={s} frame={frame} base="/aqara-s1-plus" />);
      await act(() => s.openUndo());
      await act(() => s.undoSelectBrowser('s1-backup-20261201-120000'));
      await act(() => s.undoContinue());
      await act(() => s.undoRemove());
      expect(s.store.state.screen).toBe('connect');
      expect(s.store.state.undo.appsBack).toBe(true);
      expect(s.store.state.undo.appOutcome).toBe('removed');
      expect(s.store.state.undo.inRecovery).toBe(true);

      await act(() => s.connectFel());
      expect(loaderRestored).toBe(1);
      expect(s.store.state.screen).toBe('error');
      // Put-back restarted the panel into Android -> both appsBack and inRecovery cleared!
      expect(s.store.state.undo.appsBack).toBe(false);
      expect(s.store.state.undo.inRecovery).toBe(false);
      expect(screen.getByText('Kiln removed Glassworks, then stopped before changing your panel\'s system software. Your panel may stay on "Glassworks is starting" until you finish Undo or install Glassworks again.')).toBeTruthy();
      expect(screen.getByText('Choose the backup from the version your panel is running to finish Undo.')).toBeTruthy();
      expect(screen.queryByText(/This try wrote nothing/)).toBeNull();
      expect(s.store.state.failure?.raw).toContain('The boot image was not written.');
      expect(s.store.state.failure?.raw).not.toContain('Nothing was written.');

      // Retry #1 with another wrong backup -> goes back to Remove Glassworks -> Loader -> mismatch #2 STILL shows truthful copy
      await act(() => s.undo());
      await act(() => s.undoSelectBrowser(wrong2.meta.id));
      await act(() => s.undoContinue());
      expect(s.store.state.screen).toBe('undo-remove');
      await act(() => s.undoRemove());
      expect(giveBack).toHaveBeenCalledTimes(2);
      expect(s.store.state.screen).toBe('connect');

      await act(() => s.connectFel());
      expect(loaderRestored).toBe(2);
      expect(s.store.state.screen).toBe('error');
      expect(s.store.state.undo.appsBack).toBe(false);
      expect(s.store.state.undo.inRecovery).toBe(false);
      expect(screen.getByText('Kiln removed Glassworks, then stopped before changing your panel\'s system software. Your panel may stay on "Glassworks is starting" until you finish Undo or install Glassworks again.')).toBeTruthy();

      // Retry #2 with the RIGHT backup -> goes through Remove Glassworks again, then restores boot!
      await act(() => s.undo());
      await act(() => s.undoSelectBrowser(right.meta.id));
      await act(() => s.undoContinue());
      expect(s.store.state.screen).toBe('undo-remove');
      await act(() => s.undoRemove());
      expect(giveBack).toHaveBeenCalledTimes(3);
      await act(() => s.connectFel());
      expect(s.store.state.screen).toBe('done');
      expect(uboot.flashed).toContain('boot');
      s.close();
      cleanup();
    }

    // 2. Disabled outcome ("turned off") -> says turned off, not removed
    {
      const uboot = new FakeUboot([
        ['boot', makeBoot(0x22)],
        ['vbmeta', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);
      const recipe = {
        ...s1Plus,
        backup: { ...s1Plus.backup, isPatched: async () => false },
        restoreLoader: async () => {},
      };
      const frame = {
        ...s1PlusUi,
        recipe,
        giveBack: vi.fn(async () => ({ app: 'disabled' as const, note: 'Glassworks is turned off.' })),
      };
      const s = new Session({
        recipe, frame,
        requestFel: async () => new FelDevice(new FakeBrom()),
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: async () => {},
        devices: {
          knownFastboot: async () => new Fastboot(uboot),
          requestFastboot: async () => new Fastboot(uboot),
          knownAdb: async () => undefined,
          requestAdb: async () => makePanel(),
        },
      }, initial('undo'));

      render(<Wizard session={s} frame={frame} base="/aqara-s1-plus" />);
      await act(() => s.openUndo());
      await act(() => s.undoSelectBrowser('s1-backup-20261201-120000'));
      await act(() => s.undoContinue());
      await act(() => s.undoRemove());
      await act(() => s.connectFel());
      expect(screen.getByText('Kiln turned off Glassworks, then stopped before changing your panel\'s system software. Your panel may stay on "Glassworks is starting" until you finish Undo or install Glassworks again.')).toBeTruthy();
      s.close();
      cleanup();
    }

    // 3. Removal skipped -> NEVER claims Glassworks was removed or turned off
    {
      const uboot = new FakeUboot([
        ['boot', makeBoot(0x22)],
        ['vbmeta', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);
      const recipe = {
        ...s1Plus,
        backup: { ...s1Plus.backup, isPatched: async () => false },
        restoreLoader: async () => {},
      };
      const frame = { ...s1PlusUi, recipe };
      const s = new Session({
        recipe, frame,
        requestFel: async () => new FelDevice(new FakeBrom()),
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: async () => {},
        devices: {
          knownFastboot: async () => new Fastboot(uboot),
          requestFastboot: async () => new Fastboot(uboot),
          knownAdb: async () => undefined,
          requestAdb: async () => { throw new Error('unused'); },
        },
      }, initial('undo'));

      render(<Wizard session={s} frame={frame} base="/aqara-s1-plus" />);
      await act(() => s.openUndo());
      await act(() => s.undoSelectBrowser('s1-backup-20261201-120000'));
      await act(() => s.undoContinue());
      await act(() => s.undoSkipRemove());
      await act(() => s.connectFel());
      expect(s.store.state.screen).toBe('error');
      expect(screen.queryByText(/Kiln (removed|turned off) Glassworks/)).toBeNull();
      s.close();
      cleanup();
    }

    // 4. Root rule on stops between unprovision and boot write:
    //    - refusedBackup WITH restoreLoader -> LOADER_PUT_BACK proves restart into Android -> clears appsBack & inRecovery
    //      and BackupRefused copy states Glassworks was removed (never "just as it was"), and Connect never shows
    //      "Kiln couldn’t remove Glassworks first" while appOutcome='removed'.
    //    - pendingReset & usbLostBeforeUnlock -> panel never restarted into Android -> keeps appsBack & inRecovery so
    //      the user stays on Connect / recovery instead of being sent to Remove Glassworks over ADB.
    {
      for (const kind of ['refusedBackup', 'pendingReset', 'usbLostBeforeUnlock'] as const) {
        const uboot = new FakeUboot([
          ['boot', makeBoot(0x22)],
          ['vbmeta', new Uint8Array(4096)],
          ['bootloader', new Uint8Array(4096)],
          ['misc', new Uint8Array(4096)],
          ['super', 0x60000000],
        ]);
        if (kind === 'pendingReset') uboot.data('misc').set(wipeMessage(), 0);
        const recipe = {
          ...s1Plus,
          fel: kind === 'usbLostBeforeUnlock'
            ? { ...s1Plus.fel, boot: async () => { throw new Error('transfer error: device lost'); } }
            : s1Plus.fel,
          backup: {
            ...s1Plus.backup,
            isPatched: async () => false,
            ...(kind === 'refusedBackup' ? { checkUndo: async () => { throw new BackupRefused('wrong Copy B'); } } : {}),
          },
          restoreLoader: async () => {},
        };
        const frame = {
          ...s1PlusUi,
          recipe,
          giveBack: vi.fn(async () => ({ app: 'removed' as const, inRecovery: true, note: 'Glassworks is removed.' })),
        };
        const s = new Session({
          recipe, frame,
          requestFel: async () => new FelDevice(new FakeBrom()),
          asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
          hasAsset: async () => true,
          backups: store,
          loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
          sleep: async () => {},
          devices: {
            knownFastboot: async () => new Fastboot(uboot),
            requestFastboot: async () => new Fastboot(uboot),
            knownAdb: async () => undefined,
            requestAdb: async () => makePanel(),
          },
        }, initial('undo'));

        render(<Wizard session={s} frame={frame} base="/aqara-s1-plus" />);
        await act(() => s.openUndo());
        await act(() => s.undoSelectBrowser('s1-backup-20261201-120000'));
        await act(() => s.undoContinue());
        await act(() => s.undoRemove());
        expect(s.store.state.undo.appsBack, kind).toBe(true);
        expect(s.store.state.undo.inRecovery, kind).toBe(true);

        await act(() => s.connectFel());
        expect(s.store.state.screen, kind).toBe('error');
        if (kind === 'refusedBackup') {
          expect(s.store.state.putBack).toBe(true);
          expect(s.store.state.undo.appsBack).toBe(false);
          expect(s.store.state.undo.inRecovery).toBe(false);
          expect(screen.getAllByText(/Kiln removed Glassworks, then stopped before changing your panel's system software/).length).toBeGreaterThan(0);
          expect(document.body.textContent).not.toContain('just as it was');
          await act(() => { s.retryConnection(); });
          expect(screen.queryByText(/Kiln couldn’t remove Glassworks first/)).toBeNull();
          await act(() => s.openUndo());
          await act(() => s.undoContinue());
          expect(s.store.state.screen).toBe('undo-remove');
        } else if (kind === 'pendingReset') {
          expect(s.store.state.undo.resetWaiting).toBe(true);
          expect(s.store.state.undo.appsBack).toBe(true);
          expect(s.store.state.undo.inRecovery).toBe(true);
        } else {
          expect(s.store.state.undo.appsBack).toBe(true);
          expect(s.store.state.undo.inRecovery).toBe(true);
          await act(() => { s.retryConnection(); });
          expect(s.store.state.screen).toBe('connect');
        }
        s.close();
        cleanup();
      }
    }

    // 5. Loader KEPT (unreadable boot after Remove Glassworks with inRecovery: true) -> openLink + inRecovery + appsBack stay true,
    //    copy combines app-removed + dark-screen recovery-kept warning, and dropping openLink clears appsBack + inRecovery!
    {
      const uboot = new FakeUboot([
        ['boot', new Uint8Array(64 << 10).fill(0xaa)],
        ['vbmeta', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);
      const recipe = {
        ...s1Plus,
        backup: { ...s1Plus.backup, isPatched: async () => false },
        restoreLoader: async () => { throw new Error('must not restore loader on unreadable boot'); },
      };
      const frame = {
        ...s1PlusUi,
        recipe,
        giveBack: vi.fn(async () => ({ app: 'removed' as const, inRecovery: true, note: 'Glassworks is removed and the panel is restarting into recovery mode.' })),
      };
      const s = new Session({
        recipe, frame,
        requestFel: async () => new FelDevice(new FakeBrom()),
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: async () => {},
        devices: {
          knownFastboot: async () => new Fastboot(uboot),
          requestFastboot: async () => new Fastboot(uboot),
          knownAdb: async () => undefined,
          requestAdb: async () => makePanel(),
        },
      }, initial('undo'));

      render(<Wizard session={s} frame={frame} base="/aqara-s1-plus" />);
      await act(() => s.openUndo());
      await act(() => s.undoSelectBrowser('s1-backup-20261201-120000'));
      await act(() => s.undoContinue());
      await act(() => s.undoRemove());
      await act(() => s.connectFel());
      expect(s.store.state.screen).toBe('error');
      expect(s.store.state.loaderKept).toBe(true);
      // Loader was kept (no restart) -> inRecovery and appsBack stay true while openLink is alive
      // AND stay true even if the user leaves the error screen via retryConnection (panel is still in recovery with unreadable boot).
      expect(s.store.state.undo.inRecovery).toBe(true);
      expect(s.store.state.undo.appsBack).toBe(true);
      expect(screen.getByText("Kiln removed Glassworks, then stopped before changing your panel's system software. Recovery mode is still open, so its screen stays dark until you finish Undo.")).toBeTruthy();
      expect(screen.getByText("Kiln couldn't check whether this backup fits your panel. Choose the right backup to finish Undo, or restore this backup if you're sure it belongs to this panel.")).toBeTruthy();
      await act(() => { s.retryConnection(); });
      expect(s.store.state.undo.appsBack).toBe(true);
      expect(s.store.state.undo.inRecovery).toBe(true);
      s.close();
      cleanup();
    }
  }, 15_000);

  describe('post-boot-write retries keep appsBack and inRecovery until boot is restored or proved whole', () => {
    async function setupCutBootSession(opts: {
      secondAttempt: 'fail-before-unlock' | 'usb-read-error-on-retry' | 'interrupted-then-retry' | 'whole-boot-put-back';
    }) {
      const idb = installFakeIdb(); restoreIdb = idb.restore;
      const store = new BackupStore(`cut-boot-${opts.secondAttempt}-db`);
      const stockBoot = makeMultiBlockBoot(0x11, 0xaa);
      const patchedBoot = makeMultiBlockBoot(0x11, 0xbb);
      const otherWholeBoot = makeMultiBlockBoot(0x33, 0xcc);
      const tornBoot = spliceHalfBoot(stockBoot, patchedBoot, 2, 0xee);
      await saveCustomBootBackup(store, 's1-backup-20261201-120000', '2026-12-01T12:00:00Z', stockBoot);

      const kv = new Map<string, string>();
      const storage = {
        getItem: (k: string) => kv.get(k) ?? null,
        setItem: (k: string, v: string) => { kv.set(k, v); },
        removeItem: (k: string) => { kv.delete(k); },
      };

      const uboot = new FakeUboot([
        ['boot', patchedBoot.slice()],
        ['vbmeta', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);

      let connectAttempt = 0;
      let cancelOneFelPicker = opts.secondAttempt === 'usb-read-error-on-retry';
      const giveBack = vi.fn(async () => ({
        app: 'removed' as const,
        inRecovery: true,
        note: 'Glassworks is removed and the panel is restarting into recovery mode.',
      }));
      const restoreLoader = vi.fn(async () => {});

      const origFelBoot = s1Plus.fel.boot;
      const recipe: typeof s1Plus = {
        ...s1Plus,
        fel: {
          ...s1Plus.fel,
          reconnectAskAfterMs: 0,
          boot: async (...args) => {
            if (connectAttempt === 2 && opts.secondAttempt === 'fail-before-unlock') {
              throw new Error('USB cable disconnected before unlock');
            }
            return origFelBoot(...args);
          },
        },
        backup: {
          ...s1Plus.backup,
          isPatched: async () => false,
          // Treat the healthy multi-block boot as whole and tornBoot as half-written.
          isWholeBoot: async (b) => b.length === otherWholeBoot.length && b.every((v, i) => v === otherWholeBoot[i]),
        },
        restoreLoader,
      };
      const frame = { ...s1PlusUi, recipe, giveBack };

      const makeLink = (attempt: number) => {
        if (attempt === 2 && opts.secondAttempt === 'whole-boot-put-back') {
          uboot.data('boot').set(otherWholeBoot);
        }
        const fb = new Fastboot(uboot);
        const origFlash = fb.flashVerified.bind(fb);
        const origRead = fb.readPartition.bind(fb);
        fb.readPartition = async (part, onProgress) => {
          if (attempt === 2 && opts.secondAttempt === 'usb-read-error-on-retry' && part === 'boot') {
            throw new Error('transfer error: the device was disconnected');
          }
          return origRead(part, onProgress);
        };
        fb.flashVerified = async (part, data, onProgress) => {
          if (attempt === 1 && part === 'boot') {
            onProgress?.('write', 2 * BLK, data.length);
            await origFlash('boot', tornBoot);
            throw new Error('transfer error: the device was disconnected');
          }
          return origFlash(part, data, onProgress);
        };
        return fb;
      };

      const makePanel = () => ({
        run: vi.fn(async () => ({ out: '4.6.20\n', code: 0 })),
        push: vi.fn(async () => {}),
        close: vi.fn(async () => {}),
      });

      const s = new Session({
        recipe,
        frame,
        interruptedStorage: storage,
        requestFel: async () => {
          if (connectAttempt >= 1 && cancelOneFelPicker) {
            cancelOneFelPicker = false;
            throw new DOMException('No device selected', 'NotFoundError');
          }
          connectAttempt += 1;
          const fel = new FelDevice(new FakeBrom()) as FelDevice & { hadTemporaryLoader?: boolean };
          if (connectAttempt >= 2) fel.hadTemporaryLoader = true;
          return fel;
        },
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: () => new Promise((r) => setTimeout(r, 0)),
        devices: {
          knownFastboot: async () => makeLink(connectAttempt),
          requestFastboot: async () => makeLink(connectAttempt),
          knownAdb: async () => undefined,
          requestAdb: async () => makePanel(),
        },
      }, initial('undo'));

      await s.openUndo();
      await s.undoSelectBrowser('s1-backup-20261201-120000');
      await s.undoContinue();
      await s.undoRemove();
      expect(giveBack).toHaveBeenCalledTimes(1);
      expect(s.store.state.undo).toMatchObject({ appsBack: true, inRecovery: true });

      // Attempt 1: cable pulled during boot write.
      await s.connectFel();
      expect(s.store.state.screen).toBe('error');
      expect(s.store.state.undo).toMatchObject({ appsBack: true, inRecovery: true, bootWriteStarted: true });
      return { s, giveBack, restoreLoader, store, storage, uboot, recipe, frame, makeLink, makePanel };
    }

    it('(a) retry fails before unlock after cable pull during boot write: keeps appsBack & inRecovery and finishes without re-running Remove Glassworks', async () => {
      const { s, giveBack } = await setupCutBootSession({ secondAttempt: 'fail-before-unlock' });
      try {
        // Attempt 2: fails in bootFromFel before unlock.
        s.retryConnection();
        await s.connectFel();
        expect(s.store.state.screen).toBe('error');
        expect(s.store.state.undo.appsBack).toBe(true);
        expect(s.store.state.undo.inRecovery).toBe(true);

        // Going back to Backup -> Continue must go straight to Connect (never Remove Glassworks).
        await s.openUndo();
        await s.undoContinue();
        expect(s.store.state.screen).toBe('connect');

        // Attempt 3: connects to torn boot -> "Your restore stopped partway" -> Continue this restore -> Done!
        await s.connectFel();
        expect(s.store.state.screen).toBe('error');
        expect(s.store.state.failure?.bootCheckStop?.interrupted).toBe(true);
        await s.undoRestoreAnyway();
        expect(s.store.state.screen).toBe('done');
        expect(giveBack).toHaveBeenCalledTimes(1);
      } finally {
        s.close();
      }
    });

    it('(b) retry cancels USB picker or hits a USB read error before writing (new attempt touched=false): keeps appsBack & inRecovery and finishes without Remove Glassworks', async () => {
      const { s, giveBack } = await setupCutBootSession({ secondAttempt: 'usb-read-error-on-retry' });
      try {
        // Attempt 2a: user cancels the USB picker (NotFoundError) on retry.
        s.retryConnection();
        await s.connectFel();
        expect(s.store.state.screen).toBe('error');
        expect(s.store.state.undo.appsBack).toBe(true);
        expect(s.store.state.undo.inRecovery).toBe(true);

        // Attempt 2b: connects, then disconnects while reading boot (new attempt has touched=false, wrote=false, no openLink).
        s.retryConnection();
        await s.connectFel();
        expect(s.store.state.screen).toBe('error');
        expect(s.store.state.undo.appsBack).toBe(true);
        expect(s.store.state.undo.inRecovery).toBe(true);

        // Attempt 3: reconnects straight from Connect -> interrupted -> Continue this restore -> Done!
        s.retryConnection();
        expect(s.store.state.screen).toBe('connect');
        await s.connectFel();
        expect(s.store.state.failure?.bootCheckStop?.interrupted).toBe(true);
        await s.undoRestoreAnyway();
        expect(s.store.state.screen).toBe('done');
        expect(giveBack).toHaveBeenCalledTimes(1);
      } finally {
        s.close();
      }
    });

    it('(c) retry stops on interrupted boot and user goes back and reconnects: keeps appsBack & inRecovery and finishes without re-running Remove Glassworks', async () => {
      const { s, giveBack } = await setupCutBootSession({ secondAttempt: 'interrupted-then-retry' });
      try {
        // Attempt 2: reaches torn boot -> stops with openLink and interrupted=true.
        s.retryConnection();
        await s.connectFel();
        expect(s.store.state.screen).toBe('error');
        expect(s.store.state.failure?.bootCheckStop?.interrupted).toBe(true);

        // User goes back via retryConnection (drops openLink) and reconnects fresh.
        s.retryConnection();
        expect(s.store.state.screen).toBe('connect');
        expect(s.store.state.undo.appsBack).toBe(true);
        expect(s.store.state.undo.inRecovery).toBe(true);

        // Going back to Backup -> Continue also stays on Connect (never UndoRemove).
        await s.openUndo();
        await s.undoContinue();
        expect(s.store.state.screen).toBe('connect');

        // Attempt 3: reconnects -> interrupted -> Continue this restore -> Done!
        await s.connectFel();
        expect(s.store.state.failure?.bootCheckStop?.interrupted).toBe(true);
        await s.undoRestoreAnyway();
        expect(s.store.state.screen).toBe('done');
        expect(giveBack).toHaveBeenCalledTimes(1);
      } finally {
        s.close();
      }
    });

    it('(d) LOADER_PUT_BACK after proving a connected panel has a whole boot drops bootWriteStarted, appsBack, and inRecovery (keeping storage record when not resuming via Go to recovery)', async () => {
      const { s, restoreLoader, storage } = await setupCutBootSession({ secondAttempt: 'whole-boot-put-back' });
      try {
        s.retryConnection();
        await s.connectFel();
        expect(s.store.state.screen).toBe('error');
        expect(restoreLoader).toHaveBeenCalledTimes(1);
        expect(s.store.state.putBack).toBe(true);
        expect(s.store.state.undo.bootWriteStarted).toBe(false);
        expect(s.store.state.undo.appsBack).toBe(false);
        expect(s.store.state.undo.inRecovery).toBe(false);
        // Same-tab retry was not via "Go to recovery", so another panel's interrupted record stays in storage.
        expect(storage.getItem('kiln.interruptedRestore.aqara-s1-plus')).not.toBeNull();
        await s.openUndo();
        await s.undoContinue();
        expect(s.store.state.screen).toBe('undo-remove');
        expect(s.store.state.undo.interruptedHint).toBe(true);
      } finally {
        s.close();
      }
    });

    it('(e) after a reload with a saved interrupted fingerprint, UndoRemove explains it and leads with Go to recovery without trusting the record in Loader', async () => {
      const { s, store, storage, recipe, frame, makeLink, makePanel } = await setupCutBootSession({ secondAttempt: 'interrupted-then-retry' });
      s.close();

      // New Session simulates a page reload (same localStorage fingerprint record, fresh UndoState).
      const reloaded = new Session({
        recipe,
        frame,
        interruptedStorage: storage,
        requestFel: async () => {
          const fel = new FelDevice(new FakeBrom()) as FelDevice & { hadTemporaryLoader?: boolean };
          fel.hadTemporaryLoader = true;
          return fel;
        },
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: () => new Promise((r) => setTimeout(r, 0)),
        devices: {
          knownFastboot: async () => makeLink(2),
          requestFastboot: async () => makeLink(2),
          knownAdb: async () => undefined,
          requestAdb: async () => makePanel(),
        },
      }, initial('undo'));
      try {
        render(<Wizard session={reloaded} frame={frame} base="/aqara-s1-plus" />);
        await act(() => reloaded.openUndo());
        await act(() => reloaded.undoSelectBrowser('s1-backup-20261201-120000'));
        await act(() => reloaded.undoContinue());

        expect(reloaded.store.state.screen).toBe('undo-remove');
        expect(reloaded.store.state.undo.interruptedHint).toBe(true);
        expect(reloaded.store.state.undo.appsBack).toBe(false);
        expect(screen.getByText('A restore stopped partway earlier')).toBeTruthy();
        expect(screen.getByRole('button', { name: 'Go to recovery' }).className).toMatch(/\bember\b/);
        expect(screen.getByRole('button', { name: 'Remove Glassworks' }).className).toMatch(/\bghost\b/);

        // Clicking Go to recovery lands on Connect without a misleading "Skipped removing Glassworks" note.
        await act(() => reloaded.undoContinueInterrupted());
        expect(reloaded.store.state.screen).toBe('connect');
        expect(reloaded.store.state.undo.skipped).toBeFalsy();
        expect(screen.queryByText('Skipped removing Glassworks')).toBeNull();

        // Loader still runs its real boot check -> proves interrupted -> Continue this restore -> Done!
        await act(() => reloaded.connectFel());
        expect(reloaded.store.state.failure?.bootCheckStop?.interrupted).toBe(true);
        await act(() => reloaded.undoRestoreAnyway());
        expect(reloaded.store.state.screen).toBe('done');
      } finally {
        reloaded.close();
        cleanup();
      }
    });

    it('(f) stale interrupted record: "Go to recovery" on a panel reinstalled elsewhere (whole boot) stops before writing, puts loader back, drops the record, and leads to Remove Glassworks', async () => {
      const idb = installFakeIdb(); restoreIdb = idb.restore;
      const store = new BackupStore('stale-interrupted-db');
      const stockBoot = makeMultiBlockBoot(0x11, 0xaa);
      const patchedBoot = makeMultiBlockBoot(0x11, 0xbb); // whole patched boot matching stock kernel/dtb
      await saveCustomBootBackup(store, 's1-backup-20261201-120000', '2026-12-01T12:00:00Z', stockBoot);

      const kv = new Map<string, string>();
      const storage = {
        getItem: (k: string) => kv.get(k) ?? null,
        setItem: (k: string, v: string) => { kv.set(k, v); },
        removeItem: (k: string) => { kv.delete(k); },
      };
      const stockFile = await backupFile('boot', stockBoot);
      kv.set('kiln.interruptedRestore.aqara-s1-plus', JSON.stringify({
        backupBootSha256: stockFile.sha256,
        length: patchedBoot.length,
        before: Array.from({ length: Math.ceil(patchedBoot.length / BLK) }, () => '00'.repeat(16)),
      }));

      const uboot = new FakeUboot([
        ['boot', patchedBoot.slice()],
        ['vbmeta', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);
      const restoreLoader = vi.fn(async () => {});
      const giveBack = vi.fn(async () => ({
        app: 'removed' as const,
        inRecovery: true,
        note: 'Glassworks is removed and the panel is restarting into recovery mode.',
      }));
      const recipe: typeof s1Plus = {
        ...s1Plus,
        backup: {
          ...s1Plus.backup,
          isPatched: async (b) => Buffer.from(b).equals(patchedBoot),
          isWholeBoot: async () => true,
        },
        restoreLoader,
      };
      const frame = { ...s1PlusUi, recipe, giveBack };
      const makePanel = () => ({
        run: vi.fn(async () => ({ out: '4.6.20\n', code: 0 })),
        push: vi.fn(async () => {}),
        close: vi.fn(async () => {}),
      });
      const s = new Session({
        recipe,
        frame,
        interruptedStorage: storage,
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
          requestAdb: async () => makePanel(),
        },
      }, initial('undo'));
      try {
        render(<Wizard session={s} frame={frame} base="/aqara-s1-plus" />);
        await act(() => s.openUndo());
        await act(() => s.undoSelectBrowser('s1-backup-20261201-120000'));
        await act(() => s.undoContinue());
        expect(s.store.state.screen).toBe('undo-remove');
        expect(screen.getByText('A restore stopped partway earlier')).toBeTruthy();

        await act(() => s.undoContinueInterrupted());
        expect(s.store.state.screen).toBe('connect');
        expect(s.store.state.undo.resumingInterrupted).toBe(true);

        await act(() => s.connectFel());
        expect(uboot.flashed).toEqual([]);
        expect(restoreLoader).toHaveBeenCalledTimes(1);
        expect(kv.has('kiln.interruptedRestore.aqara-s1-plus')).toBe(false);
        expect(s.store.state.screen).toBe('undo-remove');
        expect(s.store.state.undo.interruptedHint).toBe(false);
        expect(s.store.state.undo.resumingInterrupted).toBe(false);
        expect(screen.getByText('Your panel’s system software is intact')).toBeTruthy();
        expect(screen.getByRole('button', { name: 'Remove Glassworks' }).className).toMatch(/\bember\b/);

        await act(() => s.undoRemove());
        expect(giveBack).toHaveBeenCalledTimes(1);
        await act(() => s.connectFel());
        expect(s.store.state.screen).toBe('done');
        expect(uboot.flashed).toContain('boot');
      } finally {
        s.close();
        cleanup();
      }
    });

    it.each([
      { name: 'S1 cut in vbmeta', dualCopy: false, cutAt: 'vbmeta' as const, wantParts: ['boot', 'vbmeta', 'bootloader'] },
      { name: 'S1 cut in bootloader', dualCopy: false, cutAt: 'bootloader' as const, wantParts: ['boot', 'vbmeta', 'bootloader'] },
      { name: 'dual-copy cut in Copy A (uboot_a)', dualCopy: true, cutAt: 'uboot_a' as const, wantParts: ['boot', 'uboot_a'] },
      { name: 'cut during boot read-back after boot was fully written', dualCopy: false, cutAt: 'boot-verify' as const, wantParts: ['boot', 'vbmeta', 'bootloader'] },
    ])('(g) $name -> reload -> "Go to recovery" carries on and writes/verifies every part to Done', async (c) => {
      const idb = installFakeIdb(); restoreIdb = idb.restore;
      const store = new BackupStore(`post-boot-cut-${c.cutAt}-db`);
      const stockBoot = makeMultiBlockBoot(0x11, 0xaa);
      const patchedBoot = makeMultiBlockBoot(0x11, 0xbb);
      const stockVbmeta = new Uint8Array(4096).fill(0x5a);
      const stockBootloader = new Uint8Array(4096).fill(0x5b);
      const stockCopyA = new Uint8Array(4096).fill(0x5c);
      const files = await Promise.all([
        backupFile('boot', stockBoot),
        backupFile('vbmeta', stockVbmeta),
        backupFile('bootloader', stockBootloader),
        ...(c.dualCopy ? [backupFile('uboot_a', stockCopyA)] : []),
      ]);
      await store.save({
        id: 's1-backup-20261201-120000',
        created: '2026-12-01T12:00:00Z',
        bootWasPatched: false,
        files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
      }, files);

      const kv = new Map<string, string>();
      const storage = {
        getItem: (k: string) => kv.get(k) ?? null,
        setItem: (k: string, v: string) => { kv.set(k, v); },
        removeItem: (k: string) => { kv.delete(k); },
      };

      const uboot = new FakeUboot([
        ['boot', patchedBoot.slice()],
        ['vbmeta', new Uint8Array(4096).fill(0x11)],
        ['bootloader', new Uint8Array(4096).fill(0x22)],
        ...(c.dualCopy ? [['uboot_a', new Uint8Array(4096).fill(0x33)] as [string, Uint8Array]] : []),
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);

      const restoreLoader = vi.fn(async () => {});
      const giveBack = vi.fn(async () => ({
        app: 'removed' as const,
        inRecovery: true,
        note: 'Glassworks is removed and the panel is restarting into recovery mode.',
      }));
      const recipe: typeof s1Plus = {
        ...s1Plus,
        backup: {
          ...s1Plus.backup,
          parts: c.dualCopy ? ['boot', 'uboot_a'] : ['boot', 'vbmeta', 'bootloader'],
          restore: c.wantParts,
          ours: undefined,
          isPatched: async () => false,
          isWholeBoot: async () => true,
        },
        ...(c.dualCopy ? { restoreLoader } : {}),
      };
      const frame = { ...s1PlusUi, recipe, giveBack };
      const makePanel = () => ({
        run: vi.fn(async () => ({ out: '4.6.20\n', code: 0 })),
        push: vi.fn(async () => {}),
        close: vi.fn(async () => {}),
      });

      const makeCutLink = () => {
        const fb = new Fastboot(uboot);
        const origFlash = fb.flashVerified.bind(fb);
        fb.flashVerified = async (part, data, onProgress) => {
          if (c.cutAt === 'boot-verify' && part === 'boot') {
            // boot was completely written to storage, then cable pulled during read-back verification.
            uboot.data('boot').set(data);
            onProgress?.('write', data.length, data.length);
            onProgress?.('verify', 64 * 1024, data.length);
            throw new Error('transfer error: the device was disconnected');
          }
          if (part === c.cutAt) {
            // Half-write this post-boot partition, then pull the cable.
            uboot.data(part).fill(0xee, 0, Math.floor(data.length / 2));
            onProgress?.('write', Math.floor(data.length / 2), data.length);
            throw new Error('transfer error: the device was disconnected');
          }
          return origFlash(part, data, onProgress);
        };
        return fb;
      };

      // Attempt 1: normal Remove Glassworks -> boot writes fully -> cable pulled during vbmeta / bootloader / uboot_a / boot read-back.
      const s1 = new Session({
        recipe,
        frame,
        interruptedStorage: storage,
        requestFel: async () => new FelDevice(new FakeBrom()),
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: () => new Promise((r) => setTimeout(r, 0)),
        devices: {
          knownFastboot: async () => makeCutLink(),
          requestFastboot: async () => makeCutLink(),
          knownAdb: async () => undefined,
          requestAdb: async () => makePanel(),
        },
      }, initial('undo'));
      try {
        await s1.openUndo();
        await s1.undoSelectBrowser('s1-backup-20261201-120000');
        await s1.undoContinue();
        await s1.undoRemove();
        await s1.connectFel();
        expect(s1.store.state.screen).toBe('error');
        expect(kv.has('kiln.interruptedRestore.aqara-s1-plus')).toBe(true);
      } finally {
        s1.close();
      }

      // Attempt 2: page reload (new Session) -> sees saved record -> user clicks "Go to recovery" ->
      // boot on panel already byte-matches the backup (stockAlready: true) -> must NOT throw StaleInterruptedRecordError;
      // must carry on and write + verify every restore partition to Done!
      uboot.flashed.length = 0;
      const verified: string[] = [];
      const makeRecoverLink = () => {
        const fb = new Fastboot(uboot);
        const origFlash = fb.flashVerified.bind(fb);
        fb.flashVerified = async (part, data, onProgress) => {
          await origFlash(part, data, onProgress);
          verified.push(part);
        };
        return fb;
      };
      const s2 = new Session({
        recipe,
        frame,
        interruptedStorage: storage,
        requestFel: async () => {
          const fel = new FelDevice(new FakeBrom()) as FelDevice & { hadTemporaryLoader?: boolean };
          if (c.dualCopy) fel.hadTemporaryLoader = true;
          return fel;
        },
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: () => new Promise((r) => setTimeout(r, 0)),
        devices: {
          knownFastboot: async () => makeRecoverLink(),
          requestFastboot: async () => makeRecoverLink(),
          knownAdb: async () => undefined,
          requestAdb: async () => makePanel(),
        },
      }, initial('undo'));
      try {
        render(<Wizard session={s2} frame={frame} base="/aqara-s1-plus" />);
        await act(() => s2.openUndo());
        await act(() => s2.undoSelectBrowser('s1-backup-20261201-120000'));
        await act(() => s2.undoContinue());
        expect(s2.store.state.screen).toBe('undo-remove');
        expect(s2.store.state.undo.interruptedHint).toBe(true);

        await act(() => s2.undoContinueInterrupted());
        expect(s2.store.state.screen).toBe('connect');
        expect(s2.store.state.undo.resumingInterrupted).toBe(true);

        await act(() => s2.connectFel());
        expect(s2.store.state.screen).toBe('done');
        expect(verified).toEqual(c.wantParts);
        expect(uboot.flashed).toEqual(c.wantParts);
        expect(restoreLoader).not.toHaveBeenCalled();
        expect(giveBack).toHaveBeenCalledTimes(1); // never re-ran Remove Glassworks
        expect(kv.has('kiln.interruptedRestore.aqara-s1-plus')).toBe(false);
        expect(Array.from(uboot.data('boot'))).toEqual(Array.from(stockBoot));
        if (c.dualCopy) {
          expect(Array.from(uboot.data('uboot_a'))).toEqual(Array.from(stockCopyA));
        } else {
          expect(Array.from(uboot.data('vbmeta'))).toEqual(Array.from(stockVbmeta));
          expect(Array.from(uboot.data('bootloader'))).toEqual(Array.from(stockBootloader));
        }
      } finally {
        s2.close();
        cleanup();
      }
    });

    it.each([
      { name: 'whole mismatched boot with SAME backup drops record and hint', mode: 'same-backup' as const, wantRecordKept: false },
      { name: 'whole mismatched boot with ANOTHER backup keeps record and hint', mode: 'other-backup' as const, wantRecordKept: true },
      { name: 'USB read error during boot compare keeps record and hint', mode: 'read-error' as const, wantRecordKept: true },
    ])('(h) Go to recovery: $name', async (c) => {
      const idb = installFakeIdb(); restoreIdb = idb.restore;
      const store = new BackupStore(`go-recovery-record-${c.mode}-db`);
      const recordBoot = makeMultiBlockBoot(0x11, 0xaa);
      const otherBackupBoot = makeMultiBlockBoot(0x22, 0xaa);
      const panelWholeBoot = makeMultiBlockBoot(0x44, 0xbb); // whole boot from different firmware
      await saveCustomBootBackup(store, 's1-backup-20261201-120000', '2026-12-01T12:00:00Z', recordBoot);
      await saveCustomBootBackup(store, 's1-backup-20261202-120000', '2026-12-02T12:00:00Z', otherBackupBoot);

      const kv = new Map<string, string>();
      const storage = {
        getItem: (k: string) => kv.get(k) ?? null,
        setItem: (k: string, v: string) => { kv.set(k, v); },
        removeItem: (k: string) => { kv.delete(k); },
      };
      const recordFile = await backupFile('boot', recordBoot);
      kv.set('kiln.interruptedRestore.aqara-s1-plus', JSON.stringify({
        backupBootSha256: recordFile.sha256,
        length: panelWholeBoot.length,
        before: Array.from({ length: Math.ceil(panelWholeBoot.length / BLK) }, () => '00'.repeat(16)),
      }));

      const uboot = new FakeUboot([
        ['boot', panelWholeBoot.slice()],
        ['vbmeta', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);
      const restoreLoader = vi.fn(async () => {});
      const recipe: typeof s1Plus = {
        ...s1Plus,
        backup: { ...s1Plus.backup, isPatched: async () => false, isWholeBoot: async () => true },
        restoreLoader,
      };
      const frame = { ...s1PlusUi, recipe, giveBack: vi.fn(async () => ({ app: 'removed' as const, inRecovery: true, note: 'ok' })) };
      const makeLink = () => {
        const fb = new Fastboot(uboot);
        const origRead = fb.readPartition.bind(fb);
        fb.readPartition = async (part, onProgress) => {
          if (c.mode === 'read-error' && part === 'boot') {
            throw new Error('transfer error: the device was disconnected');
          }
          return origRead(part, onProgress);
        };
        return fb;
      };
      const s = new Session({
        recipe,
        frame,
        interruptedStorage: storage,
        requestFel: async () => new FelDevice(new FakeBrom()),
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: () => new Promise((r) => setTimeout(r, 0)),
        devices: {
          knownFastboot: async () => makeLink(),
          requestFastboot: async () => makeLink(),
          knownAdb: async () => undefined,
          requestAdb: async () => ({ run: vi.fn(async () => ({ out: '4.6.20\n', code: 0 })), push: vi.fn(async () => {}), close: vi.fn(async () => {}) }),
        },
      }, initial('undo'));
      try {
        await s.openUndo();
        await s.undoSelectBrowser(c.mode === 'other-backup' ? 's1-backup-20261202-120000' : 's1-backup-20261201-120000');
        await s.undoContinue();
        expect(s.store.state.screen).toBe('undo-remove');
        expect(s.store.state.undo.interruptedHint).toBe(true);

        await s.undoContinueInterrupted();
        await s.connectFel();
        expect(s.store.state.screen).toBe('error');
        expect(s.store.state.putBack).toBe(true);
        expect(restoreLoader).toHaveBeenCalledTimes(1);
        expect(kv.has('kiln.interruptedRestore.aqara-s1-plus')).toBe(c.wantRecordKept);
        expect(s.store.state.undo.interruptedHint).toBe(c.wantRecordKept);

        await s.openUndo();
        await s.undoContinue();
        expect(s.store.state.screen).toBe('undo-remove');
        expect(s.store.state.undo.interruptedHint).toBe(c.wantRecordKept);
      } finally {
        s.close();
      }
    });

    it('(i) loader put-back fails once after stale record -> unconfirmed-loader error keeps record; retry succeeds -> stale note and record gone', async () => {
      const idb = installFakeIdb(); restoreIdb = idb.restore;
      const store = new BackupStore('stale-unconfirmed-retry-db');
      const stockBoot = makeMultiBlockBoot(0x11, 0xaa);
      const patchedBoot = makeMultiBlockBoot(0x11, 0xbb);
      await saveCustomBootBackup(store, 's1-backup-20261201-120000', '2026-12-01T12:00:00Z', stockBoot);

      const kv = new Map<string, string>();
      const storage = {
        getItem: (k: string) => kv.get(k) ?? null,
        setItem: (k: string, v: string) => { kv.set(k, v); },
        removeItem: (k: string) => { kv.delete(k); },
      };
      const stockFile = await backupFile('boot', stockBoot);
      kv.set('kiln.interruptedRestore.aqara-s1-plus', JSON.stringify({
        backupBootSha256: stockFile.sha256,
        length: patchedBoot.length,
        before: Array.from({ length: Math.ceil(patchedBoot.length / BLK) }, () => '00'.repeat(16)),
      }));

      const uboot = new FakeUboot([
        ['boot', patchedBoot.slice()],
        ['vbmeta', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);
      let putBackCalls = 0;
      const restoreLoader = vi.fn(async () => {
        putBackCalls += 1;
        if (putBackCalls === 1) throw new Error('USB cable disconnected during Copy A');
      });
      const recipe: typeof s1Plus = {
        ...s1Plus,
        backup: { ...s1Plus.backup, isPatched: async (b) => Buffer.from(b).equals(patchedBoot), isWholeBoot: async () => true },
        restoreLoader,
      };
      const frame = { ...s1PlusUi, recipe, giveBack: vi.fn(async () => ({ app: 'removed' as const, inRecovery: true, note: 'ok' })) };
      const s = new Session({
        recipe,
        frame,
        interruptedStorage: storage,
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
          requestAdb: async () => ({ run: vi.fn(async () => ({ out: '4.6.20\n', code: 0 })), push: vi.fn(async () => {}), close: vi.fn(async () => {}) }),
        },
      }, initial('undo'));
      try {
        render(<Wizard session={s} frame={frame} base="/aqara-s1-plus" />);
        await act(() => s.openUndo());
        await act(() => s.undoSelectBrowser('s1-backup-20261201-120000'));
        await act(() => s.undoContinue());
        await act(() => s.undoContinueInterrupted());

        // First try: whole patched boot triggers StaleInterruptedRecordError, then restoreLoader fails -> unconfirmed loader, record kept!
        await act(() => s.connectFel());
        expect(s.store.state.screen).toBe('error');
        expect(s.store.state.failure?.happened).toContain('original loader');
        expect(kv.has('kiln.interruptedRestore.aqara-s1-plus')).toBe(true);
        expect(uboot.flashed).toEqual([]);

        // Retry: restoreLoader succeeds -> takes normal stale path, drops record, lands on Remove Glassworks with stale note.
        await act(() => { s.retryConnection(); });
        await act(() => s.connectFel());
        expect(s.store.state.screen).toBe('undo-remove');
        expect(kv.has('kiln.interruptedRestore.aqara-s1-plus')).toBe(false);
        expect(s.store.state.undo.interruptedHint).toBe(false);
        expect(screen.getByText('Your panel’s system software is intact')).toBeTruthy();
        expect(uboot.flashed).toEqual([]);
      } finally {
        s.close();
        cleanup();
      }
    });

    it('(j) UndoRemove ADB connect error: keeps interrupted hint & Go to recovery without "Nothing was changed" when record exists; keeps today’s behavior without record or after give-back started', async () => {
      const stockBoot = makeMultiBlockBoot(0x11, 0xaa);
      const stockFile = await backupFile('boot', stockBoot);

      async function runCase(opts: { withRecord: boolean; startGiveBack: boolean }) {
        const idb = installFakeIdb(); restoreIdb = idb.restore;
        const store = new BackupStore(`undo-remove-err-${opts.withRecord}-${opts.startGiveBack}-db`);
        await saveCustomBootBackup(store, 's1-backup-20261201-120000', '2026-12-01T12:00:00Z', stockBoot);
        const kv = new Map<string, string>();
        const storage = {
          getItem: (k: string) => kv.get(k) ?? null,
          setItem: (k: string, v: string) => { kv.set(k, v); },
          removeItem: (k: string) => { kv.delete(k); },
        };
        if (opts.withRecord) {
          kv.set('kiln.interruptedRestore.aqara-s1-plus', JSON.stringify({
            backupBootSha256: stockFile.sha256,
            length: stockBoot.length,
            before: Array.from({ length: Math.ceil(stockBoot.length / BLK) }, () => '00'.repeat(16)),
          }));
        }
        const recipe: typeof s1Plus = { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async () => false } };
        const frame = {
          ...s1PlusUi,
          recipe,
          giveBack: vi.fn(async () => { throw new Error('adb disconnected mid-uninstall'); }),
        };
        const s = new Session({
          recipe,
          frame,
          interruptedStorage: storage,
          requestFel: () => new Promise(() => {}),
          asset: async () => new Uint8Array(0),
          hasAsset: async () => false,
          backups: store,
          loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
          devices: {
            knownFastboot: async () => undefined,
            requestFastboot: () => new Promise(() => {}),
            knownAdb: async () => undefined,
            requestAdb: opts.startGiveBack
              ? async () => ({ run: vi.fn(async () => ({ out: '4.6.20\n', code: 0 })), push: vi.fn(async () => {}), close: vi.fn(async () => {}) })
              : async () => { throw new Error('No panel answered over USB'); },
          },
        }, initial('undo'));
        try {
          render(<Wizard session={s} frame={frame} base="/aqara-s1-plus" />);
          await act(() => s.openUndo('keep'));
          await act(() => s.undoSelectBrowser('s1-backup-20261201-120000'));
          await act(() => s.undoContinue());
          await act(() => s.undoRemove());
          return {
            s,
            text: document.body.textContent ?? '',
            hasHint: Boolean(screen.queryByText('A restore stopped partway earlier')),
            goToRecoveryBtn: screen.queryByRole('button', { name: 'Go to recovery' }),
            removeBtn: screen.queryByRole('button', { name: 'Remove Glassworks' }),
            tryAgainBtn: screen.queryByRole('button', { name: 'Try again' }),
          };
        } finally {
          s.close();
          cleanup();
          restoreIdb?.();
          restoreIdb = undefined;
        }
      }

      // 1. With record, panel dark (ADB connect failed before give-back started): hint + ember Go to recovery + ghost Remove Glassworks stay visible; no "Nothing was changed".
      const darkPanel = await runCase({ withRecord: true, startGiveBack: false });
      expect(darkPanel.hasHint).toBe(true);
      expect(darkPanel.goToRecoveryBtn?.className).toMatch(/\bember\b/);
      expect(darkPanel.removeBtn?.className).toMatch(/\bghost\b/);
      expect(darkPanel.text).toContain("Kiln couldn't connect to your panel");
      expect(darkPanel.text).not.toMatch(/Nothing was changed/i);

      // 2. Without record, ADB connect failed: today's behavior (no hint, ember Try again, says "Nothing was changed").
      const noRecord = await runCase({ withRecord: false, startGiveBack: false });
      expect(noRecord.hasHint).toBe(false);
      expect(noRecord.goToRecoveryBtn).toBeNull();
      expect(noRecord.tryAgainBtn?.className).toMatch(/\bember\b/);
      expect(noRecord.text).toMatch(/Nothing was changed/i);

      // 3. With record, give-back actually started on panel and failed: today's behavior (hides hint & Go to recovery, ember Try again, no "Nothing was changed").
      const startedFailed = await runCase({ withRecord: true, startGiveBack: true });
      expect(startedFailed.hasHint).toBe(false);
      expect(startedFailed.goToRecoveryBtn).toBeNull();
      expect(startedFailed.tryAgainBtn?.className).toMatch(/\bember\b/);
      expect(startedFailed.text).not.toMatch(/Nothing was changed/i);
    });

    it('(k) finishing an Install clears any old interrupted-restore record so a later Undo does not show the dark-panel hint', async () => {
      const idb = installFakeIdb(); restoreIdb = idb.restore;
      const store = new BackupStore('install-clears-interrupted-db');
      const stockBoot = makeMultiBlockBoot(0x11, 0xaa);
      const stockFile = await backupFile('boot', stockBoot);
      const kv = new Map<string, string>();
      const storage = {
        getItem: (k: string) => kv.get(k) ?? null,
        setItem: (k: string, v: string) => { kv.set(k, v); },
        removeItem: (k: string) => { kv.delete(k); },
      };
      kv.set('kiln.interruptedRestore.aqara-s1-plus', JSON.stringify({
        backupBootSha256: stockFile.sha256,
        length: stockBoot.length,
        before: Array.from({ length: Math.ceil(stockBoot.length / BLK) }, () => '00'.repeat(16)),
      }));

      const uboot = new FakeUboot([
        ['boot', stockBoot.slice()],
        ['vbmeta', new Uint8Array(4096).fill(0x5a)],
        ['vbmeta_system', new Uint8Array(4096)],
        ['vbmeta_vendor', new Uint8Array(4096)],
        ['dtbo', new Uint8Array(4096)],
        ['misc', new Uint8Array(4096)],
        ['recovery', new Uint8Array(4096)],
        ['env', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096).fill(0x5a)],
        ['super', 0x60000000],
      ]);
      const recipe: typeof s1Plus = {
        ...s1Plus,
        checkLayout: async () => 'layout ok',
        backup: { ...s1Plus.backup, isPatched: async () => false },
        patchBoot: async () => makeMultiBlockBoot(0x11, 0xbb),
        writesBeforeBoot: async () => [],
      };
      const frame = { ...s1PlusUi, recipe };
      const s = new Session({
        recipe,
        frame,
        interruptedStorage: storage,
        requestFel: async () => new FelDevice(new FakeBrom()),
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: async () => {},
        devices: {
          knownFastboot: async () => new Fastboot(uboot),
          requestFastboot: async () => new Fastboot(uboot),
          knownAdb: async () => ({ run: async () => ({ out: '1\n', code: 0 }), push: async () => {}, close: async () => {} }),
          requestAdb: async () => ({ run: async () => ({ out: '1\n', code: 0 }), push: async () => {}, close: async () => {} }),
        },
      }, initial('install'));
      try {
        await s.connectFel();
        expect(kv.has('kiln.interruptedRestore.aqara-s1-plus')).toBe(false);
        await s.openUndo();
        await s.undoContinue();
        expect(s.store.state.undo.interruptedHint).toBe(false);
      } finally {
        s.close();
      }
    });

    it.each([
      { name: 'distinct panel serials (never logged or stored)', withSerials: true },
      { name: 'no panel identity available (cannot tell panels apart)', withSerials: false },
    ])('(l) Panel A cut during boot write -> Panel B of same model plugged in -> "Try again" refuses writing B without Remove Glassworks ($name)', async (c) => {
      const idb = installFakeIdb(); restoreIdb = idb.restore;
      const store = new BackupStore(`panel-swap-${c.withSerials}-db`);
      const stockBoot = makeMultiBlockBoot(0x11, 0xaa);
      const patchedBoot = makeMultiBlockBoot(0x11, 0xbb); // same firmware on both Panel A and Panel B!
      await saveCustomBootBackup(store, 's1-backup-20261201-120000', '2026-12-01T12:00:00Z', stockBoot);

      const kv = new Map<string, string>();
      const storage = {
        getItem: (k: string) => kv.get(k) ?? null,
        setItem: (k: string, v: string) => { kv.set(k, v); },
        removeItem: (k: string) => { kv.delete(k); },
      };

      const ubootA = new FakeUboot([
        ['boot', patchedBoot.slice()],
        ['vbmeta', new Uint8Array(4096).fill(0x5a)],
        ['bootloader', new Uint8Array(4096).fill(0x5a)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);
      const ubootB = new FakeUboot([
        ['boot', patchedBoot.slice()], // Panel B still runs whole Glassworks boot, Glassworks NOT removed!
        ['vbmeta', new Uint8Array(4096).fill(0x5a)],
        ['bootloader', new Uint8Array(4096).fill(0x5a)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);

      let attempt = 0;
      const restoreLoader = vi.fn(async () => {});
      const giveBack = vi.fn(async () => ({ app: 'removed' as const, inRecovery: true, note: 'Glassworks is removed.' }));
      const recipe: typeof s1Plus = {
        ...s1Plus,
        backup: { ...s1Plus.backup, isPatched: async (b) => Buffer.from(b).equals(patchedBoot), isWholeBoot: async () => true },
        restoreLoader,
      };
      const frame = { ...s1PlusUi, recipe, giveBack };
      const makeLink = () => {
        const isA = attempt === 1;
        const fb = new Fastboot(isA ? ubootA : ubootB);
        const origGetvar = fb.getvar.bind(fb);
        fb.getvar = async (name) => {
          if (name === 'serialno') return c.withSerials ? (isA ? 'SECRET-PANEL-A' : 'SECRET-PANEL-B') : '';
          return origGetvar(name);
        };
        const origFlash = fb.flashVerified.bind(fb);
        fb.flashVerified = async (part, data, onProgress) => {
          if (isA && part === 'boot') {
            onProgress?.('write', 2 * BLK, data.length);
            throw new Error('transfer error: cable pulled on Panel A');
          }
          return origFlash(part, data, onProgress);
        };
        return fb;
      };
      const s = new Session({
        recipe,
        frame,
        interruptedStorage: storage,
        requestFel: async () => { attempt += 1; return new FelDevice(new FakeBrom()); },
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: async () => {},
        devices: {
          knownFastboot: async () => makeLink(),
          requestFastboot: async () => makeLink(),
          knownAdb: async () => undefined,
          requestAdb: async () => ({ run: async () => ({ out: '4.6.20\n', code: 0 }), push: async () => {}, close: async () => {} }),
        },
      }, initial('undo'));
      try {
        await s.openUndo();
        await s.undoSelectBrowser('s1-backup-20261201-120000');
        await s.undoContinue();
        await s.undoRemove();
        expect(giveBack).toHaveBeenCalledTimes(1);

        // Attempt 1: Panel A cut during boot write.
        await s.connectFel();
        expect(s.store.state.screen).toBe('error');
        expect(s.store.state.undo.appsBack).toBe(true);
        expect(s.store.state.undo.bootWriteStarted).toBe(true);

        // Attempt 2: User swaps to Panel B (same model, same firmware, Glassworks still on) and clicks "Try again"!
        s.retryConnection();
        await s.connectFel();
        // Must NOT write Panel B! Must restore Panel B's loader, clear flags, and send user to Remove Glassworks.
        expect(ubootB.flashed).toEqual([]);
        expect(restoreLoader).toHaveBeenCalledTimes(1);
        expect(s.store.state.screen).toBe('undo-remove');
        expect(s.store.state.undo.appsBack).toBe(false);
        expect(s.store.state.undo.inRecovery).toBe(false);
        expect(s.store.state.undo.bootWriteStarted).toBe(false);

        // Raw serials must NEVER appear in logs, storage, or diagnostics!
        const allLogs = s.store.state.log.join('\n');
        const allStorage = [...kv.values()].join('\n');
        expect(allLogs).not.toContain('SECRET-PANEL-A');
        expect(allLogs).not.toContain('SECRET-PANEL-B');
        expect(allStorage).not.toContain('SECRET-PANEL-A');
        expect(allStorage).not.toContain('SECRET-PANEL-B');
      } finally {
        s.close();
      }
    });

    it('(m) Remove Glassworks succeeding clears bootWriteStarted so panel B finishes on its first recovery connect without a needless second round', async () => {
      const idb = installFakeIdb(); restoreIdb = idb.restore;
      const store = new BackupStore('remove-clears-boot-write-started-db');
      const stockBoot = makeMultiBlockBoot(0x11, 0xaa);
      const patchedBoot = makeMultiBlockBoot(0x11, 0xbb);
      await saveCustomBootBackup(store, 's1-backup-20261201-120000', '2026-12-01T12:00:00Z', stockBoot);

      const ubootA = new FakeUboot([
        ['boot', patchedBoot.slice()],
        ['vbmeta', new Uint8Array(4096).fill(0x5a)],
        ['bootloader', new Uint8Array(4096).fill(0x5a)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);
      const ubootB = new FakeUboot([
        ['boot', patchedBoot.slice()],
        ['vbmeta', new Uint8Array(4096).fill(0x5a)],
        ['bootloader', new Uint8Array(4096).fill(0x5a)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);

      let attempt = 0;
      const giveBack = vi.fn(async () => ({ app: 'removed' as const, inRecovery: true, note: 'Glassworks is removed.' }));
      const recipe: typeof s1Plus = {
        ...s1Plus,
        backup: { ...s1Plus.backup, isPatched: async (b) => Buffer.from(b).equals(patchedBoot), isWholeBoot: async () => true },
      };
      const frame = { ...s1PlusUi, recipe, giveBack };
      const makeLink = () => {
        const isA = attempt === 1;
        const fb = new Fastboot(isA ? ubootA : ubootB);
        const origGetvar = fb.getvar.bind(fb);
        fb.getvar = async (name) => (name === 'serialno' ? '' : origGetvar(name));
        const origFlash = fb.flashVerified.bind(fb);
        fb.flashVerified = async (part, data, onProgress) => {
          if (isA && part === 'boot') {
            onProgress?.('write', 2 * BLK, data.length);
            throw new Error('transfer error: cable pulled on Panel A');
          }
          return origFlash(part, data, onProgress);
        };
        return fb;
      };
      const s = new Session({
        recipe,
        frame,
        requestFel: async () => { attempt += 1; return new FelDevice(new FakeBrom()); },
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: async () => {},
        devices: {
          knownFastboot: async () => makeLink(),
          requestFastboot: async () => makeLink(),
          knownAdb: async () => undefined,
          requestAdb: async () => ({ run: async () => ({ out: '4.6.20\n', code: 0 }), push: async () => {}, close: async () => {} }),
        },
      }, initial('undo'));
      try {
        // Attempt 1: Panel A cut during boot write after skipping Remove Glassworks -> bootWriteStarted=true, appsBack=false.
        await s.openUndo('factory');
        await s.undoSelectBrowser('s1-backup-20261201-120000');
        await s.undoContinue();
        await s.undoSkipRemove();
        await s.connectFel();
        expect(s.store.state.screen).toBe('error');
        expect(s.store.state.undo.bootWriteStarted).toBe(true);

        // User switches to Panel B, opens Undo again (keeps bootWriteStarted=true), and runs Remove Glassworks on Panel B.
        // Because Android answered over ADB and removal succeeded, bootWriteStarted must clear to false.
        await s.openUndo('keep');
        await s.undoSelectBrowser('s1-backup-20261201-120000');
        await s.undoContinue();
        expect(s.store.state.screen).toBe('undo-remove');
        await s.undoRemove();
        expect(giveBack).toHaveBeenCalledTimes(1);
        expect(s.store.state.undo.bootWriteStarted).toBe(false);
        expect(s.store.state.screen).toBe('connect');

        // First recovery connect on Panel B finishes straight to Done without a needless second round!
        await s.connectFel();
        expect(s.store.state.screen).toBe('done');
        expect(giveBack).toHaveBeenCalledTimes(1);
        expect(ubootB.flashed).toEqual(['boot', 'vbmeta', 'bootloader']);
      } finally {
        s.close();
      }
    });
  });

  describe('table-driven stop-point matrix across frame families (root rule: clear flags only on proven restart into Android)', () => {
    type Family = 'rockusb-dual-copy' | 'ram-only-fel' | 'no-compare-boot';
    type StopPoint =
      | 'before-unlock'
      | 'after-unlock-connect'
      | 'during-compare'
      | 'first-chunk-before-progress'
      | 'middle-of-boot-write'
      | 'during-uboot-a'
      | 'verify-fail'
      | 'wipe-failed';

    const cases: {
      family: Family;
      stop: StopPoint;
      wantAppsBack: boolean;
      wantInRecovery: boolean;
      wantBootWriteStarted: boolean;
      wantNextScreen: 'connect' | 'undo-remove';
      wantHappened: RegExp;
    }[] = [
      { family: 'rockusb-dual-copy', stop: 'before-unlock', wantAppsBack: true, wantInRecovery: true, wantBootWriteStarted: false, wantNextScreen: 'connect', wantHappened: /apps were changed earlier/i },
      { family: 'ram-only-fel', stop: 'before-unlock', wantAppsBack: true, wantInRecovery: true, wantBootWriteStarted: false, wantNextScreen: 'connect', wantHappened: /apps were changed earlier/i },
      { family: 'rockusb-dual-copy', stop: 'after-unlock-connect', wantAppsBack: true, wantInRecovery: true, wantBootWriteStarted: false, wantNextScreen: 'connect', wantHappened: /apps were changed earlier/i },
      { family: 'rockusb-dual-copy', stop: 'during-compare', wantAppsBack: true, wantInRecovery: true, wantBootWriteStarted: false, wantNextScreen: 'connect', wantHappened: /still in recovery mode/i },
      { family: 'ram-only-fel', stop: 'during-compare', wantAppsBack: true, wantInRecovery: true, wantBootWriteStarted: false, wantNextScreen: 'connect', wantHappened: /apps were changed earlier/i },
      { family: 'rockusb-dual-copy', stop: 'first-chunk-before-progress', wantAppsBack: true, wantInRecovery: true, wantBootWriteStarted: true, wantNextScreen: 'connect', wantHappened: /may have started writing/i },
      { family: 'ram-only-fel', stop: 'first-chunk-before-progress', wantAppsBack: true, wantInRecovery: true, wantBootWriteStarted: true, wantNextScreen: 'connect', wantHappened: /may have started writing/i },
      { family: 'no-compare-boot', stop: 'first-chunk-before-progress', wantAppsBack: true, wantInRecovery: true, wantBootWriteStarted: true, wantNextScreen: 'connect', wantHappened: /may have started writing/i },
      { family: 'rockusb-dual-copy', stop: 'middle-of-boot-write', wantAppsBack: true, wantInRecovery: true, wantBootWriteStarted: true, wantNextScreen: 'connect', wantHappened: /may have started writing/i },
      { family: 'rockusb-dual-copy', stop: 'during-uboot-a', wantAppsBack: true, wantInRecovery: true, wantBootWriteStarted: true, wantNextScreen: 'connect', wantHappened: /already started writing/i },
      { family: 'rockusb-dual-copy', stop: 'verify-fail', wantAppsBack: true, wantInRecovery: true, wantBootWriteStarted: true, wantNextScreen: 'connect', wantHappened: /may have started writing/i },
      { family: 'ram-only-fel', stop: 'wipe-failed', wantAppsBack: true, wantInRecovery: false, wantBootWriteStarted: false, wantNextScreen: 'connect', wantHappened: /original software is back|was restored/i },
    ];

    it.each(cases)('$family / $stop -> appsBack=$wantAppsBack inRecovery=$wantInRecovery bootWriteStarted=$wantBootWriteStarted next=$wantNextScreen', async (c) => {
      const idb = installFakeIdb(); restoreIdb = idb.restore;
      const store = new BackupStore(`matrix-${c.family}-${c.stop}-db`);
      const stockBoot = makeMultiBlockBoot(0x11, 0xaa);
      const patchedBoot = makeMultiBlockBoot(0x11, 0xbb);
      const files = await Promise.all([
        backupFile('boot', stockBoot),
        backupFile('vbmeta', new Uint8Array(4096).fill(0x5a)),
        backupFile('bootloader', new Uint8Array(4096).fill(0x5a)),
        backupFile('uboot_a', new Uint8Array(4096).fill(0x42)),
      ]);
      await store.save({
        id: 's1-backup-20261201-120000',
        created: '2026-12-01T12:00:00Z',
        bootWasPatched: false,
        files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
      }, files);

      const uboot = new FakeUboot([
        ['boot', patchedBoot.slice()],
        ['vbmeta', new Uint8Array(4096)],
        ['bootloader', new Uint8Array(4096)],
        ['uboot_a', new Uint8Array(4096).fill(0x42)],
        ['misc', new Uint8Array(4096)],
        ['super', 0x60000000],
      ]);

      const hasLoader = c.family === 'rockusb-dual-copy';
      const origFelBoot = s1Plus.fel.boot;
      const recipe: typeof s1Plus = {
        ...s1Plus,
        fel: {
          ...s1Plus.fel,
          reconnectAskAfterMs: 0,
          boot: async (...args) => {
            if (c.stop === 'before-unlock') throw new Error('USB cable disconnected before unlock');
            return origFelBoot(...args);
          },
        },
        backup: {
          ...s1Plus.backup,
          parts: ['boot', 'vbmeta', 'bootloader', 'uboot_a'],
          restore: c.stop === 'during-uboot-a' ? ['boot', 'uboot_a'] : ['boot'],
          ours: undefined,
          isPatched: async () => false,
          compareBoot: c.family === 'no-compare-boot' ? undefined : s1Plus.backup.compareBoot,
          isWholeBoot: c.family === 'no-compare-boot' ? undefined : async () => false,
        },
        ...(hasLoader ? { restoreLoader: async () => {} } : {}),
      };
      const frame = {
        ...s1PlusUi,
        recipe,
        giveBack: vi.fn(async () => ({ app: 'removed' as const, inRecovery: true, note: 'Glassworks is removed.' })),
      };

      const makeLink = () => {
        const fb = new Fastboot(uboot);
        const origRead = fb.readPartition.bind(fb);
        const origFlash = fb.flashVerified.bind(fb);
        fb.readPartition = async (part, onProgress) => {
          if (c.stop === 'during-compare' && part === 'boot') {
            throw new Error('transfer error: the device was disconnected');
          }
          return origRead(part, onProgress);
        };
        fb.flashVerified = async (part, data, onProgress) => {
          if (c.stop === 'first-chunk-before-progress' && part === 'boot') {
            throw new Error('transfer error: the device was disconnected');
          }
          if (c.stop === 'middle-of-boot-write' && part === 'boot') {
            onProgress?.('write', 2 * BLK, data.length);
            throw new Error('transfer error: the device was disconnected');
          }
          if (c.stop === 'during-uboot-a' && part === 'uboot_a') {
            onProgress?.('write', 1024, data.length);
            throw new Error('transfer error: the device was disconnected');
          }
          if (c.stop === 'verify-fail' && part === 'boot') {
            onProgress?.('write', data.length, data.length);
            onProgress?.('verify', 64 * 1024, data.length);
            throw new Error('boot: read-back does not match what was written');
          }
          if (c.stop === 'wipe-failed' && part === 'misc') {
            throw new Error('misc write failed');
          }
          return origFlash(part, data, onProgress);
        };
        return fb;
      };

      const s = new Session({
        recipe,
        frame,
        requestFel: async () => {
          const fel = new FelDevice(new FakeBrom()) as FelDevice & { hadTemporaryLoader?: boolean };
          if (hasLoader && c.stop === 'during-compare') fel.hadTemporaryLoader = true;
          return fel;
        },
        asset: async (n) => (n === 'uboot-spl' ? makeSpl(0x9000) : new Uint8Array(4096)),
        hasAsset: async () => true,
        backups: store,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: () => new Promise((r) => setTimeout(r, 0)),
        devices: {
          knownFastboot: async () => makeLink(),
          requestFastboot: async () => makeLink(),
          knownAdb: async () => undefined,
          requestAdb: async () => ({ run: vi.fn(async () => ({ out: '4.6.20\n', code: 0 })), push: vi.fn(async () => {}), close: vi.fn(async () => {}) }),
        },
      }, initial('undo'));
      if (c.stop === 'after-unlock-connect') {
        const origGetFlow = (s as unknown as { getFlow: (...a: unknown[]) => unknown }).getFlow.bind(s);
        (s as unknown as { getFlow: (...a: unknown[]) => unknown }).getFlow = (...a: unknown[]) => {
          const f = origGetFlow(...a) as { connectFastboot: () => Promise<unknown> };
          f.connectFastboot = async () => { throw new Error('fastboot connect cancelled'); };
          return f;
        };
      }
      try {
        render(<Wizard session={s} frame={frame} base="/aqara-s1-plus" />);
        await act(() => s.openUndo(c.stop === 'wipe-failed' ? 'factory' : 'keep'));
        await act(() => s.undoSelectBrowser('s1-backup-20261201-120000'));
        await act(() => s.undoContinue());
        await act(() => s.undoRemove());
        expect(s.store.state.undo).toMatchObject({ appsBack: true, inRecovery: true });
        await act(() => s.connectFel());

        expect(s.store.state.screen).toBe('error');
        expect(s.store.state.undo.appsBack).toBe(c.wantAppsBack);
        expect(s.store.state.undo.inRecovery).toBe(c.wantInRecovery);
        expect(Boolean(s.store.state.undo.bootWriteStarted)).toBe(c.wantBootWriteStarted);
        expect(document.body.textContent).toMatch(c.wantHappened);

        await act(() => s.openUndo());
        await act(() => s.undoContinue());
        expect(s.store.state.screen).toBe(c.wantNextScreen);
      } finally {
        s.close();
        cleanup();
      }
    });
  });
});
