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
import { KILN } from '@glassworks/frames/kiln';
import {
  BCB_BYTES, BackupStore, backupFile, wipeMessage,
  type BackupMeta, type LoaderDevice,
} from '@glassworks/kiln-core';
import { installFakeIdb } from '../../../packages/kiln-core/test/fakeIdb';
import { frame as s1PlusUi } from './s1-frame';
import { demoBootImage } from '../src/wizard/demo';
import { Session } from '../src/wizard/session';
import { initial, undoDone } from '../src/wizard/state';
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

const FORBIDDEN_ADVICE = /put (?:your panel|it) back in recovery|try another cable|plug the cable straight|try again|unplug (?:and replug|your panel) to/i;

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
  const requestAdb = vi.fn(async () => panel);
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
      requestAdb,
    },
    download: vi.fn(),
  }, initial(opts.flow));
  const screens: string[] = [session.store.state.screen];
  session.store.subscribe(() => {
    const cur = session.store.state.screen;
    if (screens.at(-1) !== cur) screens.push(cur);
  });
  return { session, frame, fb, rebootSpy, requestAdb, screens };
}

async function flushUi() {
  for (let i = 0; i < 6; i++) {
    await act(async () => { await new Promise((r) => setTimeout(r, 0)); });
  }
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

    const finishBtn = screen.getByRole('button', { name: /^Finish the factory reset$/i });
    expect(finishBtn).toBeTruthy();
    expect(screen.queryByRole('button', { name: /Try again/i })).toBeNull();
    const helpLink = screen.getByRole('link', { name: /Get help/i });
    expect(helpLink.getAttribute('href')).toBe(frame.help.pendingReset);

    const fullText = openMoreHelpAndReadAllText();
    expect(fullText).toMatch(/hasn't changed anything/i);
    expect(fullText).toMatch(/starts normally/i);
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

    const finishBtn = screen.getByRole('button', { name: /^Finish the factory reset$/i });
    expect(screen.queryByRole('button', { name: /Try again/i })).toBeNull();
    const helpLink = screen.getByRole('link', { name: /Get help/i });
    expect(helpLink.getAttribute('href')).toBe(frame.help.pendingReset);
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

      expect(screen.queryByRole('button', { name: /Finish the factory reset/i })).toBeNull();
      expect(screen.queryByRole('button', { name: /Try again/i })).toBeNull();
      expect(screen.queryByRole('button', { name: /Undo with your backup/i })).toBeNull();
      const helpLink = screen.getByRole('link', { name: /Get help/i });
      expect(helpLink.getAttribute('href')).toBe(frame.help.pendingReset);

      const fullText = openMoreHelpAndReadAllText();
      expect(fullText).toMatch(/hasn't changed anything/i);
      expect(fullText).toMatch(/request waiting/i);
      expect(fullText).toMatch(/bootonce-bootloader/);
      expect(fullText).not.toMatch(/waiting recovery command/i);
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

  it('Point 1a + 10: Install refused -> Finish -> Backup -> Continue -> Recovery -> restore -> Done, never undo-remove, no adb, Done notes skipped radio', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('pending-p1a');
    await saveStockBackup(store);
    const u = makeSmallUboot(wipeMessage());
    const { session, frame, requestAdb, screens } = makeHarness({ u, store, flow: 'install' });

    render(<Wizard session={session} frame={frame} base="/aqara-s1-plus" />);
    await act(async () => { await session.connectFel(); });
    expect(session.store.state.screen).toBe('error');

    // Click real buttons from refused page to Done
    fireEvent.click(screen.getByRole('button', { name: /^Finish the factory reset$/i }));
    await flushUi();
    expect(session.store.state.screen).toBe('undo');
    expect(session.store.state.undo.depth).toBe('factory');

    fireEvent.click(screen.getByRole('button', { name: /^Continue$/i }));
    await flushUi();
    expect(session.store.state.screen).toBe('connect');
    expect(screens).not.toContain('undo-remove');
    expect(requestAdb).not.toHaveBeenCalled();
    // Connect must not show a false removed/skipped note
    expect(document.body.textContent ?? '').not.toMatch(/Glassworks is removed|skipped removing/i);

    fireEvent.click(screen.getByRole('button', { name: /^Connect$/i }));
    await flushUi();
    expect(session.store.state.screen).toBe('done');
    expect(screens).not.toContain('undo-remove');
    expect(requestAdb).not.toHaveBeenCalled();
    expect(u.flashed).toEqual(['boot', 'vbmeta', 'bootloader']);
    expect(u.rebooted).toBe(true);
    // Point 10: Done uses factory-reset body on S1 Plus (no restoresControllerFirmwareOnRemoval),
    // and reports radioSkipped with the real depth's body on frames that restore radio firmware on removal.
    expect(session.store.state.done?.body).toBe(frame.undo.factory.restored);
    const radioFrame = { ...frame, restoresControllerFirmwareOnRemoval: true };
    const factoryRadioDone = undoDone({ ready: true, appsBack: false, resetWaiting: true, depth: 'factory' }, radioFrame);
    expect(factoryRadioDone.radioSkipped).toBe(true);
    expect(factoryRadioDone.body).toBe(frame.undo.factory.restored);
    const keepRadioDone = undoDone({ ready: true, appsBack: false, resetWaiting: true, depth: 'keep' }, radioFrame);
    expect(keepRadioDone.radioSkipped).toBe(true);
    expect(keepRadioDone.body).toBe(frame.undo.keep.restored);
    session.close();
  });

  it('Point 1b: Undo with Keep refused -> Finish -> Backup -> Continue -> Recovery -> restore -> Done, no second adb', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('pending-p1b');
    await saveStockBackup(store);
    const u = makeSmallUboot(wipeMessage());
    const { session, frame, requestAdb, screens } = makeHarness({ u, store, flow: 'undo' });

    render(<Wizard session={session} frame={frame} base="/aqara-s1-plus" />);
    await act(async () => { await session.openUndo(); });
    await act(async () => { await session.undoContinue(); });
    await act(async () => { await session.undoRemove(); });
    expect(requestAdb).toHaveBeenCalledTimes(1);
    await act(async () => { await session.connectFel(); });
    expect(session.store.state.screen).toBe('error');

    const screensAfterRefusal: string[] = [];
    session.store.subscribe(() => {
      const cur = session.store.state.screen;
      if (screensAfterRefusal.at(-1) !== cur) screensAfterRefusal.push(cur);
    });

    fireEvent.click(screen.getByRole('button', { name: /^Finish the factory reset$/i }));
    await flushUi();
    expect(session.store.state.screen).toBe('undo');

    fireEvent.click(screen.getByRole('button', { name: /^Continue$/i }));
    await flushUi();
    expect(session.store.state.screen).toBe('connect');
    expect(screensAfterRefusal).not.toContain('undo-remove');

    fireEvent.click(screen.getByRole('button', { name: /^Connect$/i }));
    await flushUi();
    expect(session.store.state.screen).toBe('done');
    expect(screensAfterRefusal).not.toContain('undo-remove');
    expect(requestAdb).toHaveBeenCalledTimes(1);
    expect(u.flashed).toEqual(['boot', 'vbmeta', 'bootloader']);
    expect(u.rebooted).toBe(true);
    expect(session.store.state.done?.body).toBe(frame.undo.factory.restored);
    expect(session.store.state.done?.radioSkipped).toBeUndefined();
    expect(screens).toContain('done');
    session.close();
  });

  it('Point 1c: Finish -> Continue -> Backup in the rail -> Continue still goes to Recovery, Remove Glassworks not offered', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('pending-p1c');
    await saveStockBackup(store);
    const u = makeSmallUboot(wipeMessage());
    const { session, frame, requestAdb, screens } = makeHarness({ u, store, flow: 'install' });

    render(<Wizard session={session} frame={frame} base="/aqara-s1-plus" />);
    await act(async () => { await session.connectFel(); });
    fireEvent.click(screen.getByRole('button', { name: /^Finish the factory reset$/i }));
    await flushUi();
    fireEvent.click(screen.getByRole('button', { name: /^Continue$/i }));
    await flushUi();
    expect(session.store.state.screen).toBe('connect');

    // Remove Glassworks must not be clickable in the rail, and undoBackToRemove / undoRemove must do nothing
    expect(screen.queryByRole('button', { name: /Remove Glassworks/i })).toBeNull();
    session.undoBackToRemove();
    expect(session.store.state.screen).toBe('connect');

    // Click Backup in the rail, then Continue again -> still Recovery
    const backupRailBtn = screen.getByRole('button', { name: /Backup/i });
    fireEvent.click(backupRailBtn);
    await flushUi();
    expect(session.store.state.screen).toBe('undo');

    fireEvent.click(screen.getByRole('button', { name: /^Continue$/i }));
    await flushUi();
    expect(session.store.state.screen).toBe('connect');
    expect(screens).not.toContain('undo-remove');
    expect(requestAdb).not.toHaveBeenCalled();
    session.close();
  });

  it('Point 1d: Finish -> switch to Keep -> Continue goes straight to Recovery, refused again, nothing written', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('pending-p1d');
    await saveStockBackup(store);
    const u = makeSmallUboot(wipeMessage());
    const { session, frame, requestAdb, screens } = makeHarness({ u, store, flow: 'install' });

    render(<Wizard session={session} frame={frame} base="/aqara-s1-plus" />);
    await act(async () => { await session.connectFel(); });
    fireEvent.click(screen.getByRole('button', { name: /^Finish the factory reset$/i }));
    await flushUi();
    expect(session.store.state.screen).toBe('undo');

    // Switch depth back to Keep your settings
    fireEvent.click(screen.getByRole('radio', { name: /Keep your settings/i }));
    await flushUi();
    expect(session.store.state.undo.depth).toBe('keep');

    fireEvent.click(screen.getByRole('button', { name: /^Continue$/i }));
    await flushUi();
    expect(session.store.state.screen).toBe('connect');
    expect(screens).not.toContain('undo-remove');
    expect(requestAdb).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: /^Connect$/i }));
    await flushUi();
    expect(session.store.state.screen).toBe('error');
    expect(session.store.state.failure?.pendingReset?.kind).toBe('own-wipe');
    expect(u.flashed).toEqual([]);
    expect(u.rebooted).toBe(false);
    expect(requestAdb).not.toHaveBeenCalled();
    session.close();
  });

  it('Point 2: live announcement matches the page fix text when a factory reset is waiting', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('pending-p2');
    await saveStockBackup(store);
    const u = makeSmallUboot(wipeMessage());
    const { session, frame } = makeHarness({ u, store, flow: 'install' });

    render(<Wizard session={session} frame={frame} base="/aqara-s1-plus" />);
    await act(async () => { await session.connectFel(); });

    const fixGroup = document.querySelector('[aria-labelledby="fix-h"]');
    const fixSpan = fixGroup?.querySelector('span')?.textContent ?? '';
    const live = document.querySelector('[aria-live="polite"]')?.textContent ?? '';
    expect(fixSpan.length).toBeGreaterThan(20);
    expect(live).toContain(fixSpan);
    session.close();
  });

  it('Point 7: no wizard frame declares both wayBack.wipe and recipe.restoreLoader', async () => {
    for (const [id, load] of Object.entries(KILN)) {
      const entry = await load();
      if (entry.kind !== 'wizard') continue;
      expect(Boolean(entry.frame.wayBack?.wipe && entry.frame.recipe.restoreLoader), id).toBe(false);
    }
  });

  it('Point 9: too-small or unreadable misc in Install and Undo shows Failure, writes nothing, never restarts', async () => {
    for (const flow of ['install', 'undo'] as const) {
      for (const mode of ['small', 'unreadable'] as const) {
        cleanup();
        const idb = installFakeIdb(); restoreIdb = idb.restore;
        const store = new BackupStore(`pending-p9-${flow}-${mode}`);
        await saveStockBackup(store);
        const u = mode === 'small'
          ? new FakeUboot([['boot', 0x10000], ['vbmeta', 0x4000], ['bootloader', 0x4000], ['misc', 1024]])
          : makeSmallUboot(new Uint8Array(BCB_BYTES));
        if (mode === 'small') u.data('boot').set(demoBootImage(0x10000), 0);
        const { session, frame, fb, rebootSpy } = makeHarness({ u, store, flow });
        if (mode === 'unreadable') {
          const origRead = fb.readPartition.bind(fb);
          vi.spyOn(fb, 'readPartition').mockImplementation(async (part, on) => {
            if (part === 'misc') throw new Error('transferIn: the device was disconnected');
            return origRead(part, on);
          });
        }

        render(<Wizard session={session} frame={frame} base="/aqara-s1-plus" />);
        if (flow === 'undo') {
          await act(async () => { await session.openUndo(); });
          await act(async () => { await session.undoContinue(); });
          await act(async () => { await session.undoRemove(); });
        }
        await act(async () => { await session.connectFel(); });

        expect(session.store.state.screen, `${flow}/${mode}`).toBe('error');
        expect(session.store.state.failure?.pendingReset, `${flow}/${mode}`).toBeUndefined();
        expect(u.flashed, `${flow}/${mode}`).toEqual([]);
        expect(u.rebooted, `${flow}/${mode}`).toBe(false);
        expect(rebootSpy, `${flow}/${mode}`).not.toHaveBeenCalled();
        expect(screen.getByRole('button', { name: /Try again/i }), `${flow}/${mode}`).toBeTruthy();
        session.close();
        restoreIdb();
        restoreIdb = undefined;
      }
    }
  });
});
