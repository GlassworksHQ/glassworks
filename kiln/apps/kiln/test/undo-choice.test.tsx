// @vitest-environment jsdom
// Choosing among saved browser backups on Undo (#5146 + fix round 1):
// - single backup in memory & lazy verification on click (point 1)
// - immediate checking state, never flashing "no backup" while loading (point 2)
// - file picked while loading still keeps "Use browser backup" (point 3)
// - storage read errors are "Couldn't read" (retryable), never "Damaged" (point 4)
// - identical restore parts collapse into one row even when env/misc differ (point 5)
// - updated pickHint wording & clearing fallbackNote on manual pick (point 6)
// - pending pick invalidated on leaving Backup & restore writes confirmed files only (point 13)
// - no lock after give-back; appsBack stays with the panel while another backup is selectable (point 14)
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { s1Plus } from '@glassworks/aqara-s1-plus-installer';
import {
  BackupIntegrityError, BackupStore, backupFile, backupZip, type BackupFile, type BackupMeta,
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
  b[48] = tag;
  return b;
}

async function saveBackup(
  store: BackupStore,
  id: string,
  created: string,
  tag: number,
  firmware?: string,
  extraParts: Record<string, Uint8Array> = {},
) {
  const parts: Record<string, Uint8Array> = {
    boot: makeBoot(tag),
    vbmeta: new Uint8Array(4096).fill(tag),
    bootloader: new Uint8Array(4096).fill(tag),
    ...extraParts,
  };
  const files = await Promise.all(Object.entries(parts).map(([p, d]) => backupFile(p, d)));
  const meta: BackupMeta = {
    id, created, bootWasPatched: false, ...(firmware ? { firmware } : {}),
    files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
  };
  await store.save(meta, files);
  return { meta, files };
}

function makeSession(store: Pick<BackupStore, 'save' | 'original' | 'files' | 'list' | 'originals'>, giveBack?: () => Promise<{ app: 'removed'; note: string }>) {
  const panel = { run: vi.fn(async () => ({ out: '', code: 0 })), push: vi.fn(async () => {}), close: vi.fn(async () => {}) };
  // Lightweight isPatched in jsdom (real bootpatch WASM is tested under node in undo-part1-real.test.ts).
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
  it('install A -> Undo -> stock update -> install B: reads only newest upfront, lazily reads A on click, and uses updated pickHint (points 1 & 6)', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-update-db');
    const a = await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x41, '4.5.80');
    const mid = await saveBackup(store, 's1-backup-20261128-113000', '2026-11-28T11:30:00Z', 0x43, '4.6.00');
    const b = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x42, '4.6.20');

    const filesSpy = vi.spyOn(store, 'files');
    const { s } = makeSession(store);
    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());

    // Point 1: only the newest backup was read (1 call, NOT 3!)
    expect(filesSpy).toHaveBeenCalledTimes(1);
    expect(filesSpy).toHaveBeenCalledWith(expect.objectContaining({ id: b.meta.id }));
    expect(s.store.state.undo.selectedId).toBe(b.meta.id);
    expect(activeBootTag(s)).toBe(0x42);
    // Point 6: new pickHint wording
    expect(screen.getByText('Kiln picked the newest one. If you have more than one panel, choose the one from the day you last installed Glassworks on this panel. If that install stopped and you tried again, choose the one from the first try.')).toBeTruthy();
    expect(screen.getByText('Firmware 4.6.20')).toBeTruthy();
    expect(screen.getByText('Firmware 4.5.80')).toBeTruthy();
    expect(screen.getByText('Firmware 4.6.00')).toBeTruthy();

    // Switch to backup A in the radio list -> reads A lazily
    const picker = screen.getByRole('radiogroup', { name: 'Saved backup to restore' });
    const radios = picker.querySelectorAll('[role="radio"]');
    expect(radios).toHaveLength(3);
    expect(radios[0]!.getAttribute('aria-checked')).toBe('true');
    fireEvent.click(radios[2]!);
    await vi.waitFor(() => expect(s.store.state.undo.selectedId).toBe(a.meta.id));
    expect(filesSpy).toHaveBeenCalledTimes(2);
    expect(filesSpy).toHaveBeenLastCalledWith(expect.objectContaining({ id: a.meta.id }));
    expect(activeBootTag(s)).toBe(0x41);
    expect(mid.meta.id).toBeTruthy();
    s.close();
  });

  it('shows checking on a lazily picked row, and if it turns out damaged marks it and restores the previous selection with a note (point 1)', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-lazy-damaged-db');
    const older = await saveBackup(store, 's1-backup-20261112-090000', '2026-11-12T09:00:00Z', 0x71, '4.5.80');
    const newest = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x72, '4.6.20');

    // Tamper with the OLDER backup (not read during openUndo because newest succeeded!)
    const raw = idb.fake.rawStore('s1-lazy-damaged-db', 'files');
    const oldBoot = raw.get(`${older.meta.id}/boot`) as BackupFile;
    const tampered = new Uint8Array(oldBoot.data); tampered[100]! ^= 0xff;
    raw.set(`${older.meta.id}/boot`, { ...oldBoot, data: tampered });

    let releaseOldRead!: () => void;
    const origFiles = store.files.bind(store);
    vi.spyOn(store, 'files').mockImplementation(async (meta) => {
      if (meta.id === older.meta.id) {
        await new Promise<void>((r) => { releaseOldRead = r; });
      }
      return origFiles(meta);
    });

    const { s } = makeSession(store);
    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());
    expect(s.store.state.undo.selectedId).toBe(newest.meta.id);

    // Click older -> shows "Checking…" on it and disables Continue while checking
    const pick = s.undoSelectBrowser(older.meta.id);
    await vi.waitFor(() => expect(releaseOldRead).toBeDefined());
    expect(s.store.state.undo.checkingId).toBe(older.meta.id);
    expect(s.store.state.undo.ready).toBe(false);
    expect(screen.getByText('Checking…')).toBeTruthy();

    // Release read -> fails integrity -> older marked Damaged, newest restored as selected with a note!
    await act(async () => { releaseOldRead(); await pick; });
    expect(s.store.state.undo.selectedId).toBe(newest.meta.id);
    expect(s.store.state.undo.ready).toBe(true);
    expect(activeBootTag(s)).toBe(0x72);
    expect(screen.getByText('Damaged')).toBeTruthy();
    expect(screen.getByText(/That saved copy is damaged and can't be used, so Kiln kept your previous backup\./)).toBeTruthy();
    s.close();
  });

  it('keeps one full read in flight and checks only the latest waiting pick (#5182)', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-race-pick-db');
    const a = await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x41, '4.5.80');
    const b = await saveBackup(store, 's1-backup-20261120-090000', '2026-11-20T09:00:00Z', 0x42, '4.6.00');
    const c = await saveBackup(store, 's1-backup-20261220-090000', '2026-12-20T09:00:00Z', 0x43, '4.6.20');

    let releaseA!: () => void;
    const origFiles = store.files.bind(store);
    const reads = vi.spyOn(store, 'files').mockImplementation(async (meta) => {
      if (meta.id === a.meta.id) await new Promise<void>((r) => { releaseA = r; });
      return origFiles(meta);
    });

    const { s } = makeSession(store);
    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());
    reads.mockClear();
    let picks!: Promise<void[]>;
    await act(async () => {
      picks = Promise.all([a, c, b].map(({ meta }) => s.undoSelectBrowser(meta.id)));
    });
    expect(reads.mock.calls.map(([meta]) => meta.id)).toEqual([a.meta.id]);
    const row = screen.getByRole('radio', { checked: true, name: /Firmware 4\.6\.00/ });
    expect(row.textContent).toContain('Firmware 4.6.00');
    expect(row.textContent).toContain('Checking…');
    expect(row.getAttribute('aria-busy')).toBe('true');
    expect(s.store.state.undo.ready).toBe(false);
    await act(async () => { releaseA(); await picks; });
    expect(reads.mock.calls.map(([meta]) => meta.id)).toEqual([a.meta.id, b.meta.id]);
    expect(s.store.state.undo.selectedId).toBe(b.meta.id);
    expect(activeBootTag(s)).toBe(0x42);
    s.close();
  });

  it('drops a waiting pick when the session closes during the initial read (#5182)', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-closed-pick-db');
    const older = await saveBackup(store, 'older', '2026-11-10T09:00:00Z', 0x41);
    await saveBackup(store, 'newer', '2026-12-20T09:00:00Z', 0x42);
    const { s } = makeSession(store);
    let release!: () => void;
    const reads = vi.spyOn(store, 'files').mockImplementationOnce(async () => {
      await new Promise<void>(resolve => { release = resolve; });
      throw new Error('storage unavailable');
    });
    const opening = s.openUndo();
    await vi.waitFor(() => expect(release).toBeDefined());
    const pick = s.undoSelectBrowser(older.meta.id);
    expect(s.store.state.undo.checkingId).toBe(older.meta.id);
    s.close();
    release();
    await Promise.all([opening, pick]);
    expect(reads).toHaveBeenCalledTimes(1);
  });

  it('shows checking immediately while browser backups load (single or multiple), never flashing "No backup saved in this browser" (point 2)', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-loading-db');
    await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x55);

    let releaseList!: () => void;
    const origOriginals = store.originals.bind(store);
    vi.spyOn(store, 'originals').mockImplementationOnce(async () => {
      await new Promise<void>((r) => { releaseList = r; });
      return origOriginals();
    });

    const { s } = makeSession(store);
    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    const opening = s.openUndo();
    await vi.waitFor(() => expect(releaseList).toBeDefined());

    expect(s.store.state.undo.checking).toBe(true);
    expect(screen.getByText('Checking saved backups')).toBeTruthy();
    expect(screen.queryByText('No backup saved in this browser')).toBeNull();
    // Choose file must NOT be ember while looking
    expect(screen.getByRole('button', { name: 'Choose file' }).className).not.toContain('ember');

    await act(async () => { releaseList(); await opening; });
    expect(s.store.state.undo.ready).toBe(true);
    expect(screen.getByText('Backup saved in this browser')).toBeTruthy();
    s.close();
  });

  it('a file picked while browser backups are still listing wins AND keeps "Use browser backup" available (point 3)', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-file-during-load-db');
    const saved = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x55);

    let releaseList!: () => void;
    const origOriginals = store.originals.bind(store);
    vi.spyOn(store, 'originals').mockImplementationOnce(async () => {
      await new Promise<void>((r) => { releaseList = r; });
      return origOriginals();
    });

    const { s } = makeSession(store);
    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    const opening = s.openUndo();
    await vi.waitFor(() => expect(releaseList).toBeDefined());

    // Pick a file BEFORE listOriginalCandidates resolves
    const zip = backupZip({ ...saved.meta, id: 's1-backup-20261221-100000' }, saved.files);
    const bytes = await new Promise<ArrayBuffer>((resolve, reject) => {
      const fr = new FileReader();
      fr.onload = () => resolve(fr.result as ArrayBuffer);
      fr.onerror = () => reject(fr.error);
      fr.readAsArrayBuffer(zip);
    });
    const file = Object.assign(new File([bytes], 'picked.zip'), { arrayBuffer: async () => bytes });
    await act(async () => { await s.undoFromFile(file); });
    expect(s.store.state.undo).toMatchObject({ source: 'file', ready: true });

    // Now browser list resolves -> file stays chosen, AND "Use browser backup" appears!
    await act(async () => { releaseList(); await opening; });
    expect(s.store.state.undo).toMatchObject({ source: 'file', ready: true, hasBrowserBackups: true });
    expect(screen.getByRole('button', { name: 'Use browser backup' })).toBeTruthy();

    // Clicking "Use browser backup" switches cleanly back to the browser backup
    fireEvent.click(screen.getByRole('button', { name: 'Use browser backup' }));
    await vi.waitFor(() => expect(s.store.state.undo).toMatchObject({ source: 'browser', ready: true, selectedId: saved.meta.id }));
    s.close();
  });

  it('a non-integrity read error is shown as "Couldn\'t read" (not "Damaged") and stays clickable to retry (point 4)', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-unreadable-retry-db');
    const older = await saveBackup(store, 's1-backup-20261112-090000', '2026-11-12T09:00:00Z', 0x71, '4.5.80');
    const newest = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x72, '4.6.20');

    let failOnce = true;
    const origFiles = store.files.bind(store);
    vi.spyOn(store, 'files').mockImplementation(async (meta) => {
      if (meta.id === newest.meta.id && failOnce) {
        failOnce = false;
        throw new DOMException('Transient IO error', 'UnknownError');
      }
      return origFiles(meta);
    });

    const { s } = makeSession(store);
    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());

    // Newest threw UnknownError -> fell back to older, marked newest "Couldn't read" (NOT "Damaged")
    expect(s.store.state.undo.selectedId).toBe(older.meta.id);
    expect(s.store.state.undo.browserBackups?.[0]?.problem).toBe('unreadable');
    expect(screen.getByText("Couldn't read")).toBeTruthy();
    expect(screen.queryByText('Damaged')).toBeNull();

    // The unreadable row is NOT disabled, and clicking it retries and succeeds!
    const picker = screen.getByRole('radiogroup', { name: 'Saved backup to restore' });
    const firstRadio = picker.querySelectorAll('[role="radio"]')[0]!;
    expect(firstRadio.hasAttribute('disabled')).toBe(false);
    fireEvent.click(firstRadio);
    await vi.waitFor(() => expect(s.store.state.undo.selectedId).toBe(newest.meta.id));
    expect(s.store.state.undo.ready).toBe(true);
    expect(s.store.state.undo.fallbackNote).toBeUndefined();
    expect(s.store.state.undo.browserBackups?.[0]?.problem).toBeUndefined();
    s.close();
  });

  it('collapses backups whose restore parts match even when env/misc differ, showing the newest date and deleting nothing (point 5)', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-restore-group-db');
    await saveBackup(store, 's1-backup-20261112-090000', '2026-11-12T09:00:00Z', 0x61, '4.5.80', {
      env: new Uint8Array([1, 2, 3]),
      misc: new Uint8Array([10, 20]),
    });
    const newer = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x61, '4.5.80', {
      env: new Uint8Array([9, 8, 7]),
      misc: new Uint8Array([99, 88]),
    });

    const { s } = makeSession(store);
    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());

    expect(s.store.state.undo.browserBackups).toHaveLength(1);
    expect(s.store.state.undo.selectedId).toBe(newer.meta.id);
    expect(screen.queryByRole('radiogroup', { name: 'Saved backup to restore' })).toBeNull();
    // Nothing was deleted from IndexedDB
    expect((await store.originals())).toHaveLength(2);
    s.close();
  });

  it('drops the fallbackNote sentence once the user manually picks another backup (point 6)', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-fallback-clear-db');
    const oldest = await saveBackup(store, 's1-backup-20261101-090000', '2026-11-01T09:00:00Z', 0x70, '4.5.00');
    const middle = await saveBackup(store, 's1-backup-20261112-090000', '2026-11-12T09:00:00Z', 0x71, '4.5.80');
    const newest = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x72, '4.6.20');

    const raw = idb.fake.rawStore('s1-fallback-clear-db', 'files');
    const bootFile = raw.get(`${newest.meta.id}/boot`) as BackupFile;
    const tampered = new Uint8Array(bootFile.data); tampered[100]! ^= 0xff;
    raw.set(`${newest.meta.id}/boot`, { ...bootFile, data: tampered });

    const { s } = makeSession(store);
    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());

    expect(s.store.state.undo.selectedId).toBe(middle.meta.id);
    expect(screen.getByText('The newest saved backup is damaged, so Kiln selected the previous one.')).toBeTruthy();

    // Pick oldest -> fallbackNote disappears!
    await act(() => s.undoSelectBrowser(oldest.meta.id));
    expect(s.store.state.undo.selectedId).toBe(oldest.meta.id);
    expect(s.store.state.undo.fallbackNote).toBeUndefined();
    expect(screen.queryByText('The newest saved backup is damaged, so Kiln selected the previous one.')).toBeNull();
    s.close();
  });

  it('two panels of one model in one browser: shows both backups cleanly, including records without firmware', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-two-panels-db');
    await saveBackup(store, 's1-backup-20261112-090000', '2026-11-12T09:00:00Z', 0x51);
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

  it('after give-back, returning to Backup keeps appsBack true and lets the user pick another valid backup, going straight to Recovery (point 14)', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-switch-after-apps-db');
    const a = await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x91, '4.5.80');
    const b = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x92, '4.6.20');

    const { s } = makeSession(store, async () => ({ app: 'removed', note: 'Glassworks is removed.' }));
    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());
    await new Promise((r) => setTimeout(r)); // adb key ready

    // Advance with B and run give-back
    await act(() => s.undoContinue());
    await act(() => s.undoRemove());
    expect(s.store.state.undo.appsBack).toBe(true);
    expect(s.store.state.screen).toBe('connect');

    // Return to Backup screen: picker is STILL shown, appsBack stays true, user can switch to A!
    await act(() => s.openUndo());
    expect(s.store.state.undo.appsBack).toBe(true);
    expect(s.store.state.undo.selectedId).toBe(b.meta.id);
    expect(screen.getByRole('radiogroup', { name: 'Saved backup to restore' })).toBeTruthy();
    await act(() => s.undoSelectBrowser(a.meta.id));
    expect(s.store.state.undo.selectedId).toBe(a.meta.id);
    expect(s.store.state.undo.appsBack).toBe(true);
    expect(activeBootTag(s)).toBe(0x91);

    // Continue goes straight to Recovery without needing Remove Glassworks again
    await act(() => s.undoContinue());
    expect(s.store.state.screen).toBe('connect');
    s.close();
  });

  it('Round 2 Point 2: does not say "Kiln picked the newest one." when checking, on damaged fallback, or after manual pick', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-r2-point2-db');
    const older = await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x61, '4.5.80');
    const newest = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x62, '4.6.20');

    // Case A: newest is damaged -> fallback to older -> must NOT say "Kiln picked the newest one."
    const raw = idb.fake.rawStore('s1-r2-point2-db', 'files');
    const bootFile = raw.get(`${newest.meta.id}/boot`) as BackupFile;
    const tampered = new Uint8Array(bootFile.data); tampered[128]! ^= 0xff;
    raw.set(`${newest.meta.id}/boot`, { ...bootFile, data: tampered });

    const { s: s1 } = makeSession(store);
    render(<Wizard session={s1} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => s1.openUndo());
    expect(screen.getByText('The newest saved backup is damaged, so Kiln selected the previous one.')).toBeTruthy();
    expect(screen.queryByText(/Kiln picked the newest one\./)).toBeNull();
    expect(screen.getByText('If you have more than one panel, choose the one from the day you last installed Glassworks on this panel. If that install stopped and you tried again, choose the one from the first try.')).toBeTruthy();
    s1.close();
    cleanup();

    // Case B: both healthy -> shows "Kiln picked the newest one." when done, drops it while checking and after manual pick
    const store2 = new BackupStore('s1-r2-point2b-db');
    const a = await saveBackup(store2, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x63, '4.5.80');
    const b = await saveBackup(store2, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x64, '4.6.20');
    let releaseRead!: () => void;
    const origFiles = store2.files.bind(store2);
    const { s: s2 } = makeSession(store2);
    render(<Wizard session={s2} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => s2.openUndo());
    expect(screen.getByText('Kiln picked the newest one. If you have more than one panel, choose the one from the day you last installed Glassworks on this panel. If that install stopped and you tried again, choose the one from the first try.')).toBeTruthy();

    // While checking another row -> drops "Kiln picked the newest one."
    vi.spyOn(store2, 'files').mockImplementationOnce(async (meta) => {
      await new Promise<void>((r) => { releaseRead = r; });
      return origFiles(meta);
    });
    let pickA!: Promise<void>;
    await act(async () => { pickA = s2.undoSelectBrowser(a.meta.id); await Promise.resolve(); });
    expect(screen.queryByText(/Kiln picked the newest one\./)).toBeNull();
    releaseRead();
    await act(() => pickA);
    expect(screen.queryByText(/Kiln picked the newest one\./)).toBeNull();

    // Even picking the newest row manually does not restore "Kiln picked the newest one."
    await act(() => s2.undoSelectBrowser(b.meta.id));
    expect(screen.queryByText(/Kiln picked the newest one\./)).toBeNull();
    expect(screen.getByText('If you have more than one panel, choose the one from the day you last installed Glassworks on this panel. If that install stopped and you tried again, choose the one from the first try.')).toBeTruthy();
    s2.close();
  });

  it('Round 2 Point 3: keeps rows enabled with aria-busy while checking, and pick B -> C (damaged) falls back to last good A', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-r2-point3-db');
    const c = await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x71, '4.4.0');
    const b = await saveBackup(store, 's1-backup-20261125-090000', '2026-11-25T09:00:00Z', 0x72, '4.5.0');
    const a = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x73, '4.6.20');

    // Corrupt C in storage
    const raw = idb.fake.rawStore('s1-r2-point3-db', 'files');
    const bootC = raw.get(`${c.meta.id}/boot`) as BackupFile;
    const badC = new Uint8Array(bootC.data); badC[200]! ^= 0xff;
    raw.set(`${c.meta.id}/boot`, { ...bootC, data: badC });

    const { s } = makeSession(store);
    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());
    expect(s.store.state.undo.selectedId).toBe(a.meta.id);

    // Gate B's read so it stays in-flight
    let releaseB!: () => void;
    const origFiles = store.files.bind(store);
    vi.spyOn(store, 'files').mockImplementation(async (meta) => {
      if (meta.id === b.meta.id) {
        await new Promise<void>((r) => { releaseB = r; });
      }
      return origFiles(meta);
    });

    // Pick B: rows MUST stay enabled (focus not lost), B is selected with aria-busy="true", only Continue is disabled
    const picker = screen.getByRole('radiogroup', { name: 'Saved backup to restore' });
    const radios = () => Array.from(picker.querySelectorAll('[role="radio"]')) as HTMLButtonElement[];
    let pickB!: Promise<void>;
    await act(async () => {
      pickB = s.undoSelectBrowser(b.meta.id);
      await Promise.resolve();
    });
    expect(radios()[0]!.disabled).toBe(false);
    expect(radios()[1]!.disabled).toBe(false);
    expect(radios()[2]!.disabled).toBe(false);
    expect(radios()[1]!.getAttribute('aria-checked')).toBe('true');
    expect(radios()[1]!.getAttribute('aria-busy')).toBe('true');
    expect((screen.getByRole('button', { name: /^Continue$/ }) as HTMLButtonElement).disabled).toBe(true);

    // Before B finishes, pick C (damaged): must mark C damaged and fall back to A (the last good backup), NOT to nothing!
    await act(async () => {
      const pickC = s.undoSelectBrowser(c.meta.id);
      releaseB();
      await Promise.all([pickB, pickC]);
    });

    expect(s.store.state.undo.selectedId).toBe(a.meta.id);
    expect(s.store.state.undo.ready).toBe(true);
    expect(activeBootTag(s)).toBe(0x73);
    expect(s.store.state.undo.browserBackups?.find((o) => o.id === c.meta.id)?.problem).toBe('damaged');
    expect(s.store.state.undo.note?.usable).toBe(true);
    s.close();
  });

  it('a pick that fails, with the previous backup unreadable too, selects nothing, says so, and lets the previous one be picked again', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-lost-previous-db');
    const older = await saveBackup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', 0x71, '4.5.80');
    const newest = await saveBackup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', 0x72, '4.6.20');
    const { s } = makeSession(store);
    render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
    await act(() => s.openUndo());
    expect(s.store.state.undo.selectedId).toBe(newest.meta.id);

    const origFiles = store.files.bind(store);
    let storageBack = false;
    vi.spyOn(store, 'files').mockImplementation(async (meta) => {
      if (meta.id === older.meta.id) throw new BackupIntegrityError('damaged');
      if (!storageBack) throw new Error('storage is busy');
      return origFiles(meta);
    });
    await act(() => s.undoSelectBrowser(older.meta.id));

    expect(s.store.state.undo.selectedId).toBeUndefined();
    expect(s.store.state.undo.ready).toBe(false);
    expect(s.store.state.undo.browserBackups?.map((o) => o.problem)).toEqual(['unreadable', 'damaged']);
    expect(screen.queryByText(/kept your previous backup/i)).toBeNull();
    expect(screen.getByText("Kiln couldn't open the saved backup")).toBeTruthy();
    expect((screen.getByRole('button', { name: /^Continue$/ }) as HTMLButtonElement).disabled).toBe(true);
    const radios = screen.getByRole('radiogroup', { name: 'Saved backup to restore' }).querySelectorAll('[role="radio"]');
    expect([...radios].map((r) => r.getAttribute('aria-checked'))).toEqual(['false', 'false']);

    // A real click on the previous row tries it again
    storageBack = true;
    fireEvent.click(radios[0]!);
    await vi.waitFor(() => { expect(s.store.state.undo.ready).toBe(true); });
    expect(s.store.state.undo.selectedId).toBe(newest.meta.id);
    expect(activeBootTag(s)).toBe(0x72);
    expect(s.store.state.undo.note).toBeUndefined();
    s.close();
  });
});
