// @vitest-environment jsdom
// Choosing among saved browser backups on Undo (#5146): newest-first default, deduplication of identical images,
// damaged-record fallback and refusal, firmware metadata display & capture, and locking during give-back.
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { s1Plus } from '@glassworks/aqara-s1-plus-installer';
import {
  BackupIntegrityError, BackupStore, backupFile, type BackupFile, type BackupMeta,
} from '@glassworks/kiln-core';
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

function makeBoot(tag: number): Uint8Array {
  const b = demoBootImage(64 << 10);
  // Put a distinct byte inside the kernel/unused area (actually inside the header name field at offset 48)
  // so isMagiskPatched stays false while SHA-256 differs per firmware/panel.
  b[48] = tag;
  return b;
}

async function saveBackup(store: BackupStore, id: string, created: string, tag: number, firmware?: string) {
  const parts: Record<string, Uint8Array> = {
    boot: makeBoot(tag),
    vbmeta: new Uint8Array(4096).fill(tag),
    bootloader: new Uint8Array(4096).fill(tag),
  };
  const files = await Promise.all(Object.entries(parts).map(([p, d]) => backupFile(p, d)));
  const meta: BackupMeta = {
    id, created, bootWasPatched: false, ...(firmware ? { firmware } : {}),
    files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
  };
  await store.save(meta, files);
  return { meta, files };
}

function makeSession(store: BackupStore, giveBack?: () => Promise<{ app: 'removed'; note: string }>) {
  const panel = { run: vi.fn(async () => ({ out: '', code: 0 })), push: vi.fn(async () => {}), close: vi.fn(async () => {}) };
  // Use a lightweight isPatched in jsdom (real bootpatch WASM is tested under node in kiln-core & frame suites).
  const recipe = { ...s1Plus, backup: { ...s1Plus.backup, isPatched: async (b: Uint8Array) => b[0] === 0xee } };
  const frame = giveBack ? { ...s1PlusUi, recipe, giveBack } : { ...s1PlusUi, recipe };
  const s = new Session({
    recipe, frame,
    requestFel: () => new Promise(() => {}),
    asset: async () => new Uint8Array(0), hasAsset: async () => false,
    backups: store,
    loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
    devices: { knownFastboot: async () => undefined, requestFastboot: () => new Promise(() => {}), knownAdb: async () => undefined, requestAdb: async () => panel },
    download: vi.fn(),
  }, initial('undo'));
  return { s, panel };
}

const activeBootTag = (s: Session) => (s as unknown as { undoFiles?: Map<string, Uint8Array> }).undoFiles?.get('boot')?.[48];

describe('Undo backup choice (#5146)', () => {
  it('install A -> Undo -> stock update -> install B: Undo defaults to B and lets the user pick A', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-update-db');
    const a = await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x41, '4.5.80');
    const b = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x42, '4.6.20');

    const { s } = makeSession(store);
    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());

    expect(s.store.state.undo.selectedId).toBe(b.meta.id);
    expect(activeBootTag(s)).toBe(0x42);
    expect(screen.getByText('Pick the one from the day you installed Glassworks on this panel.')).toBeTruthy();
    expect(screen.getByText('Firmware 4.6.20')).toBeTruthy();
    expect(screen.getByText('Firmware 4.5.80')).toBeTruthy();

    // Switch to backup A in the radio list
    const picker = screen.getByRole('radiogroup', { name: 'Saved backup to restore' });
    const radios = picker.querySelectorAll('[role="radio"]');
    expect(radios).toHaveLength(2);
    expect(radios[0]!.getAttribute('aria-checked')).toBe('true');
    fireEvent.click(radios[1]!);
    await vi.waitFor(() => expect(s.store.state.undo.selectedId).toBe(a.meta.id));
    expect(activeBootTag(s)).toBe(0x41);
    s.close();
  });

  it('two panels of one model in one browser: shows both backups cleanly, including records without firmware', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-two-panels-db');
    await saveBackup(store, 's1-backup-20261112-090000', '2026-11-12T09:00:00Z', 0x51); // no firmware
    await saveBackup(store, 's1-backup-20261215-143000', '2026-12-15T14:30:00Z', 0x52, '4.5.80');

    const { s } = makeSession(store);
    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());

    const picker = screen.getByRole('radiogroup', { name: 'Saved backup to restore' });
    expect(picker.querySelectorAll('[role="radio"]')).toHaveLength(2);
    expect(screen.queryByText(/undefined|null/)).toBeNull();
    expect(screen.getByText(/s1-backup-20261112-090000/)).toBeTruthy();
    expect(screen.getByText(/s1-backup-20261215-143000/)).toBeTruthy();
    s.close();
  });

  it('only one old backup (no firmware): renders single-backup card with its date and no backup picker', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-one-old-db');
    await saveBackup(store, 's1-backup-20261112-090000', '2026-11-12T09:00:00Z', 0x31);

    const { s } = makeSession(store);
    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());

    expect(screen.queryByRole('radiogroup', { name: 'Saved backup to restore' })).toBeNull();
    expect(screen.getByText('Backup saved in this browser')).toBeTruthy();
    expect(screen.getByText(/Nov 12, 2026/)).toBeTruthy();
    expect(screen.getByText(/s1-backup-20261112-090000 · 3 files/)).toBeTruthy();
    s.close();
  });

  it('collapses identical records (same images) to one entry with the newest date', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-identical-db');
    await saveBackup(store, 's1-backup-20261112-090000', '2026-11-12T09:00:00Z', 0x61, '4.5.80');
    const newer = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x61, '4.5.80');

    const { s } = makeSession(store);
    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());

    expect(s.store.state.undo.browserBackups).toHaveLength(1);
    expect(s.store.state.undo.selectedId).toBe(newer.meta.id);
    expect(screen.queryByRole('radiogroup', { name: 'Saved backup to restore' })).toBeNull();
    expect(screen.getByText(/s1-backup-20261220-164500/)).toBeTruthy();
    s.close();
  });

  it('skips a damaged newest record, selects the previous valid one, says so in one sentence, and disables the damaged row', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-damaged-newest-db');
    const older = await saveBackup(store, 's1-backup-20261112-090000', '2026-11-12T09:00:00Z', 0x71, '4.5.80');
    const newest = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x72, '4.6.20');

    // Corrupt newest backup's boot blob directly in storage
    const raw = idb.fake.rawStore('s1-damaged-newest-db', 'files');
    const bootFile = raw.get(`${newest.meta.id}/boot`) as BackupFile;
    const tampered = new Uint8Array(bootFile.data); tampered[100]! ^= 0xff;
    raw.set(`${newest.meta.id}/boot`, { ...bootFile, data: tampered });

    const { s } = makeSession(store);
    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());

    expect(s.store.state.undo.selectedId).toBe(older.meta.id);
    expect(s.store.state.undo.ready).toBe(true);
    expect(activeBootTag(s)).toBe(0x71);
    expect(screen.getByText('The newest saved backup is damaged, so Kiln selected the previous one.')).toBeTruthy();
    expect(screen.getByText('Damaged')).toBeTruthy();

    const picker = screen.getByRole('radiogroup', { name: 'Saved backup to restore' });
    const radios = picker.querySelectorAll('[role="radio"]');
    expect(radios[0]!.hasAttribute('disabled') || radios[0]!.getAttribute('aria-disabled') === 'true').toBe(true);
    expect(radios[1]!.getAttribute('aria-checked')).toBe('true');

    // Trying to select the damaged record does nothing
    await act(() => s.undoSelectBrowser(newest.meta.id));
    expect(s.store.state.undo.selectedId).toBe(older.meta.id);
    s.close();
  });

  it('never marks a single damaged backup as ready and still offers Choose file', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-only-damaged-db');
    const only = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x81, '4.6.20');
    const raw = idb.fake.rawStore('s1-only-damaged-db', 'files');
    const bootFile = raw.get(`${only.meta.id}/boot`) as BackupFile;
    const tampered = new Uint8Array(bootFile.data); tampered[200]! ^= 0xff;
    raw.set(`${only.meta.id}/boot`, { ...bootFile, data: tampered });
    await expect(store.files(only.meta)).rejects.toBeInstanceOf(BackupIntegrityError);

    const { s } = makeSession(store);
    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());

    expect(s.store.state.undo.ready).toBe(false);
    expect(screen.getByText('Damaged')).toBeTruthy();
    expect((screen.getByRole('button', { name: /^Continue$/ }) as HTMLButtonElement).disabled).toBe(true);
    expect((screen.getByRole('button', { name: /Choose file/ }) as HTMLButtonElement).disabled).toBe(false);
    s.close();
  });

  it('locks the chosen backup once give-back has started and ignores later selection attempts', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-lock-db');
    const a = await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x91, '4.5.80');
    const b = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x92, '4.6.20');

    const { s } = makeSession(store, async () => ({ app: 'removed', note: 'Glassworks is removed.' }));
    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());
    await new Promise((r) => setTimeout(r)); // adb key ready

    // Choose backup A before give-back
    await act(() => s.undoSelectBrowser(a.meta.id));
    expect(s.store.state.undo.selectedId).toBe(a.meta.id);
    expect(activeBootTag(s)).toBe(0x91);

    await act(() => s.undoContinue());
    await act(() => s.undoRemove());
    expect(s.store.state.undo.locked).toBe(true);

    // Return to Backup screen: locked to A, picker gone, undoSelectBrowser(B) ignored
    await act(() => s.openUndo());
    expect(screen.queryByRole('radiogroup', { name: 'Saved backup to restore' })).toBeNull();
    expect(screen.getByText('Backup for this restore')).toBeTruthy();
    await act(() => s.undoSelectBrowser(b.meta.id));
    expect(s.store.state.undo.selectedId).toBe(a.meta.id);
    expect(activeBootTag(s)).toBe(0x91);
    s.close();
  });

  it('records firmware version into the saved backup after adb connects without failing if getprop or storage fails', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-fw-capture-db');
    const rec = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x44);

    const { s } = makeSession(store);
    const panel = { run: vi.fn(async (cmd: string) => ({ out: cmd === 'getprop ro.build.display.id' ? 'QP1A.191105.004\n' : '', code: 0 })), push: vi.fn(async () => {}) };
    await (s as unknown as { recordFirmware(p: typeof panel, m: BackupMeta): Promise<void> }).recordFirmware(panel, rec.meta);
    expect((await store.original())?.firmware).toBe('QP1A.191105.004');
    // Image bytes remain completely intact
    expect((await store.files((await store.original())!)).find((f) => f.part === 'boot')!.data[48]).toBe(0x44);

    // A failing setFirmware or getprop never throws
    const brokenPanel = { run: vi.fn(async () => { throw new Error('adb disconnected'); }), push: vi.fn(async () => {}) };
    await expect((s as unknown as { recordFirmware(p: typeof brokenPanel, m: BackupMeta): Promise<void> }).recordFirmware(brokenPanel, rec.meta)).resolves.toBeUndefined();
    s.close();
  });
});
