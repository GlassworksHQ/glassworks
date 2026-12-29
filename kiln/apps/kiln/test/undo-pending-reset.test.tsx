// @vitest-environment jsdom
// Keep your settings and Install must never run into a waiting factory reset (#5189):
// - interrupted factory reset -> reconnect -> Keep: nothing written, no restart, misc unchanged
// - interrupted factory reset -> reconnect -> Install: nothing written, no restart, misc unchanged
// - interrupted factory reset -> reconnect -> Factory: works as today and finishes
// - unknown command in Undo and Install: stops safely, no reset button, no Try again, help link shown
// - frame without wayBack.wipe: misc is never read
// - Failure page for both cases in Undo and Install: right buttons, zero forbidden advice (including tips/More help)
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { s1Plus } from '@glassworks/aqara-s1-plus-installer';
import { Fastboot } from '@glassworks/fastboot';
import { FakeUboot } from '@glassworks/fel/fakes';
import {
  BCB_BYTES, BackupStore, backupFile, wipeMessage,
  type BackupMeta, type LoaderDevice,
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

const FORBIDDEN_ADVICE = /put (?:your panel|it) back in recovery|try another cable|unplug.*plug.*back|plug the cable straight|try again/i;

function makeSmallUboot(miscHead: Uint8Array) {
  const u = new FakeUboot([
    ['boot', 0x10000],
    ['vbmeta', 0x4000],
    ['bootloader', 0x4000],
    ['misc', 0x4000],
  ]);
  u.data('boot').set(demoBootImage(0x10000), 0);
  u.data('misc').set(miscHead, 0);
  return u;
}

async function saveStockBackup(store: BackupStore) {
  const boot = demoBootImage(0x10000);
  const vbmeta = new Uint8Array(0x4000);
  const bootloader = new Uint8Array(0x4000);
  const files = await Promise.all([
    backupFile('boot', boot),
    backupFile('vbmeta', vbmeta),
    backupFile('bootloader', bootloader),
  ]);
  const meta: BackupMeta = {
    id: 's1-backup-20261220-100000',
    created: '2026-12-20T10:00:00Z',
    bootWasPatched: false,
    files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
  };
  await store.save(meta, files);
  return meta;
}

function makeHarness(opts: {
  u: FakeUboot;
  store: BackupStore;
  flow: 'undo' | 'install';
  withWipe?: boolean;
}) {
  const fb = new Fastboot(opts.u);
  const rebootSpy = vi.spyOn(fb, 'reboot');
  const fel: LoaderDevice = { log: () => {}, close: async () => {} };
  const recipe = {
    ...s1Plus,
    fel: { checkChip: async () => 'ok', loader: [], boot: async () => {} },
    checkLayout: async () => 'ok',
    backup: {
      ...s1Plus.backup,
      parts: ['boot', 'vbmeta', 'bootloader', 'misc'],
      restore: ['boot', 'vbmeta', 'bootloader'],
      isPatched: async (b: Uint8Array) => b.at(0) === 0xee,
      ours: undefined,
    },
    patchBoot: async ({ backup }: { backup: ReadonlyMap<string, Uint8Array> }) => {
      const b = backup.get('boot');
      if (!b) throw new Error('missing boot');
      const out = b.slice();
      out[0] = 0xee;
      return out;
    },
    writesBeforeBoot: async () => [],
  };
  const frame = {
    ...s1PlusUi,
    recipe,
    wayBack: opts.withWipe === false
      ? { depths: ['keep', 'factory'] as const }
      : s1PlusUi.wayBack,
    giveBack: async () => ({ app: 'removed' as const, note: 'Glassworks is removed.' }),
  };
  const panel = {
    run: vi.fn(async (cmd: string) => ({ out: cmd === 'getprop sys.boot_completed' ? '1\n' : '', code: 0 })),
    push: vi.fn(async () => {}),
    close: vi.fn(async () => {}),
  };
  const session = new Session({
    recipe,
    frame,
    requestFel: async () => fel,
    asset: async () => new Uint8Array(0),
    hasAsset: async () => false,
    backups: opts.store,
    loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
    sleep: async () => {},
    devices: {
      knownFastboot: async () => fb,
      requestFastboot: async () => fb,
      knownAdb: async () => undefined,
      requestAdb: async () => panel,
    },
    download: vi.fn(),
  }, initial(opts.flow));
  return { session, frame, fb, rebootSpy };
}

function openMoreHelpAndReadAllText(): string {
  const more = screen.queryByRole('button', { name: /More help/i });
  if (more) fireEvent.click(more);
  return document.body.textContent ?? '';
}

describe('Pending factory reset protection in Undo and Install (#5189)', () => {
  it('Undo with Keep after an interrupted factory reset: writes nothing, never restarts, offers Factory reset (no Try again, no forbidden advice)', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('pending-undo-keep');
    await saveStockBackup(store);
    const u = makeSmallUboot(wipeMessage());
    const { session, frame, rebootSpy } = makeHarness({ u, store, flow: 'undo' });

    render(<Wizard session={session} frame={frame} base="/aqara-s1-plus" />);
    await act(async () => { await session.openUndo(); });
    await act(async () => { await session.undoContinue(); });
    await act(async () => { await session.undoRemove(); });
    await act(async () => { await session.connectFel(); });

    expect(u.flashed).toEqual([]);
    expect(u.rebooted).toBe(false);
    expect(rebootSpy).not.toHaveBeenCalled();
    expect(u.data('misc').subarray(0, BCB_BYTES)).toEqual(wipeMessage());
    expect(session.store.state.screen).toBe('error');

    const finishBtn = screen.getByRole('button', { name: /Finish with Reset to Aqara factory settings/i });
    expect(finishBtn).toBeTruthy();
    expect(screen.queryByRole('button', { name: /Try again/i })).toBeNull();
    expect(screen.getByRole('link', { name: /Get help/i })).toBeTruthy();

    const fullText = openMoreHelpAndReadAllText();
    expect(fullText).toMatch(/didn't write anything now/i);
    expect(fullText).toMatch(/next time it restarts/i);
    expect(fullText).toMatch(/unplug/i);
    expect(fullText).not.toMatch(FORBIDDEN_ADVICE);
    expect(screen.queryByRole('button', { name: /Undo with your backup/i })).toBeNull();

    // Clicking the main action opens Undo with Factory preselected (needs backup as always).
    await act(async () => { fireEvent.click(finishBtn); });
    expect(session.store.state.screen).toBe('undo');
    expect(session.store.state.flow).toBe('undo');
    expect(session.store.state.undo.depth).toBe('factory');
    session.close();
  });

  it('Install after an interrupted factory reset: writes nothing, never restarts, leads cleanly to Undo with Factory preselected', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('pending-install-own');
    await saveStockBackup(store);
    const u = makeSmallUboot(wipeMessage());
    const { session, frame, rebootSpy } = makeHarness({ u, store, flow: 'install' });

    render(<Wizard session={session} frame={frame} base="/aqara-s1-plus" />);
    await act(async () => { await session.connectFel(); });

    expect(u.flashed).toEqual([]);
    expect(u.rebooted).toBe(false);
    expect(rebootSpy).not.toHaveBeenCalled();
    expect(u.data('misc').subarray(0, BCB_BYTES)).toEqual(wipeMessage());
    expect(session.store.state.screen).toBe('error');

    const finishBtn = screen.getByRole('button', { name: /Finish with Reset to Aqara factory settings/i });
    expect(screen.queryByRole('button', { name: /Try again/i })).toBeNull();
    const fullText = openMoreHelpAndReadAllText();
    expect(fullText).not.toMatch(FORBIDDEN_ADVICE);

    await act(async () => { fireEvent.click(finishBtn); });
    expect(session.store.state.screen).toBe('undo');
    expect(session.store.state.flow).toBe('undo');
    expect(session.store.state.undo.depth).toBe('factory');
    session.close();
  });

  it('Undo with Factory after an interrupted factory reset: works as today and finishes', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('pending-undo-factory');
    await saveStockBackup(store);
    const u = makeSmallUboot(wipeMessage());
    const { session } = makeHarness({ u, store, flow: 'undo' });

    await session.openUndo('factory');
    await session.undoContinue();
    await session.undoSkipRemove();
    await session.connectFel();

    expect(u.flashed).toEqual(['boot', 'vbmeta', 'bootloader']);
    expect(u.data('misc').subarray(0, BCB_BYTES)).toEqual(wipeMessage());
    expect(u.rebooted).toBe(true);
    expect(session.store.state.screen).toBe('done');
    session.close();
  });

  it('unknown waiting command in Undo and Install: no reset button, no Try again, help link shown, no forbidden advice', async () => {
    const other = new Uint8Array(BCB_BYTES);
    other.set(new TextEncoder().encode('bootonce-bootloader'));

    for (const flow of ['undo', 'install'] as const) {
      cleanup();
      const idb = installFakeIdb(); restoreIdb = idb.restore;
      const store = new BackupStore(`pending-other-${flow}`);
      await saveStockBackup(store);
      const u = makeSmallUboot(other);
      const { session, frame, rebootSpy } = makeHarness({ u, store, flow });

      render(<Wizard session={session} frame={frame} base="/aqara-s1-plus" />);
      if (flow === 'undo') {
        await act(async () => { await session.openUndo(); });
        await act(async () => { await session.undoContinue(); });
        await act(async () => { await session.undoRemove(); });
      }
      await act(async () => { await session.connectFel(); });

      expect(u.flashed).toEqual([]);
      expect(u.rebooted).toBe(false);
      expect(rebootSpy).not.toHaveBeenCalled();
      expect(session.store.state.screen).toBe('error');

      expect(screen.queryByRole('button', { name: /Finish with/i })).toBeNull();
      expect(screen.queryByRole('button', { name: /Try again/i })).toBeNull();
      expect(screen.queryByRole('button', { name: /Undo with your backup/i })).toBeNull();
      expect(screen.getByRole('link', { name: /Get help/i })).toBeTruthy();

      const fullText = openMoreHelpAndReadAllText();
      expect(fullText).toMatch(/didn't write anything now/i);
      expect(fullText).toMatch(/starts recovery/i);
      expect(fullText).toMatch(/bootonce-bootloader/);
      expect(fullText).not.toMatch(FORBIDDEN_ADVICE);
      session.close();
      restoreIdb();
      restoreIdb = undefined;
    }
  });

  it('a frame without wayBack.wipe never reads misc during Keep Undo', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('pending-no-wipe-frame');
    await saveStockBackup(store);
    const u = makeSmallUboot(wipeMessage());
    const { session } = makeHarness({ u, store, flow: 'undo', withWipe: false });

    await session.openUndo();
    await session.undoContinue();
    await session.undoRemove();
    await session.connectFel();

    expect(u.commands.some((c) => c.includes('misc'))).toBe(false);
    expect(u.flashed).toEqual(['boot', 'vbmeta', 'bootloader']);
    expect(u.rebooted).toBe(true);
    session.close();
  });
});
