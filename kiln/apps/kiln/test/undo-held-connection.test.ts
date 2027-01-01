// Undo right after an install, in the same tab (a panel bench run, 2026-12-12): the set-up still held its adb
// connection, WebUSB handed Undo's connect the same claimed interface, the held connection read the new handshake's
// replies, and the connect, which had no deadline, spun with Glassworks still on the panel's screen. Undo lets go of the
// held connection before it asks for the device, and its connect gives up after UNDO_AUTH_MS.
import { describe, expect, it, vi } from 'vitest';
import type { PanelShell } from '@glassworks/adb';
import { s1Plus } from '@glassworks/aqara-s1-plus-installer';
import { backupFile, type BackupMeta } from '@glassworks/kiln-core';
import { frame as s1PlusUi } from './s1-frame';
import { demoBootImage } from '../src/wizard/demo';
import { Session, UNDO_AUTH_MS } from '../src/wizard/session';
import { initial } from '../src/wizard/state';

vi.spyOn(console, 'error').mockImplementation(() => {});

async function setup(requestAdb: (key: unknown, o?: { authMs?: number }) => Promise<PanelShell>) {
  const parts = { boot: demoBootImage(), vbmeta: new Uint8Array(4096), bootloader: new Uint8Array(4096) };
  const files = await Promise.all(Object.entries(parts).map(([p, d]) => backupFile(p, d)));
  const meta: BackupMeta = { id: 's1-backup-20261112-090000', created: '', bootWasPatched: false, firmware: '4.5.80', files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })) };
  const removed = { app: 'removed', note: 'Glassworks is removed.' } as const;
  const s = new Session({
    recipe: s1Plus, frame: { ...s1PlusUi, giveBack: async () => removed }, requestFel: () => new Promise(() => {}),
    asset: async () => new Uint8Array(0), hasAsset: async () => false,
    backups: { save: async () => {}, original: async () => meta, files: async () => files },
    loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
    devices: { knownFastboot: async () => undefined, requestFastboot: () => new Promise(() => {}), knownAdb: async () => undefined, requestAdb },
  }, initial('undo'));
  await s.openUndo();
  await new Promise((r) => setTimeout(r)); // the adb key loads
  s.store.dispatch({ type: 'undo', patch: { depth: 'keep' } });
  return s;
}

const shell = (close = vi.fn(async () => {})) => ({ run: async () => ({ out: '', code: 0 }), push: async () => {}, close }) as unknown as PanelShell & { close: typeof close };

describe('Undo right after an install, in the same tab', () => {
  it('lets go of the set-up\'s connection before it asks for the device, and gives its connect a deadline', async () => {
    const order: string[] = [];
    const held = shell(vi.fn(async () => { order.push('held closed'); }));
    const requestAdb = vi.fn(async (_key: unknown, _o?: { authMs?: number }) => { order.push('requested'); return shell(); });
    const s = await setup(requestAdb);
    (s as unknown as { panel?: PanelShell }).panel = held; // what the install's app step leaves for Done

    await s.click('undo-remove', () => s.undoRemove());

    expect(order).toEqual(['held closed', 'requested']);
    expect(requestAdb.mock.calls[0]![1]).toEqual({ authMs: UNDO_AUTH_MS });
    expect((s as unknown as { panel?: PanelShell }).panel).toBeUndefined();
    expect(s.store.state.undo).toMatchObject({ appsBack: true });
  });

  it('turns a connect that never gets in into an error, with nothing changed', async () => {
    const s = await setup(async () => { throw new Error('the device didn\'t let this browser in'); });
    await s.click('undo-remove', () => s.undoRemove());
    expect(s.store.state.undo.note).toMatchObject({ kind: 'err', title: 'Kiln couldn\'t connect to your panel' });
    expect(s.store.state.undo.note?.sub).toContain('Nothing was changed.');
    expect(s.store.state.undo.appsBack).toBeFalsy();
  });
});
