// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { BCB_BYTES, readBackupZip, readNamedBackupZip, type BackupFile, type BackupMeta, type InstallerLink, type LoaderDevice } from '@glassworks/kiln-core';
import { Firing, Failure } from '../src/wizard/screens';
import { Session } from '../src/wizard/session';
import { demoFrame as s1Demo } from './s1-frame';

afterEach(cleanup);

function makeSession(o: {
  isPatchedThrows?: boolean;
  cancelRetry?: boolean;
  flash?: InstallerLink['flashVerified'];
  onDownload?: (name: string, blob: Blob) => void;
} = {}) {
  const saved: { meta: BackupMeta; files: BackupFile[] }[] = [];
  const base = s1Demo.frame;
  const boot = new Uint8Array(64).fill(0x42);
  const parts: Record<string, Uint8Array> = Object.fromEntries(base.recipe.backup.parts.map((p) => [p, p === 'boot' ? boot : p === 'misc' ? new Uint8Array(BCB_BYTES) : new Uint8Array(32).fill(0x11)]));
  const link: InstallerLink = {
    log: () => {},
    getvar: async () => '',
    partitionSize: async (p) => parts[p]!.length,
    readPartition: async (p) => parts[p]!,
    flashVerified: o.flash ?? (async () => {}),
    reboot: async () => {},
  };
  const loader: LoaderDevice = { log: () => {}, close: async () => {} };
  const recipe = {
    ...base.recipe,
    fel: {
      ...base.recipe.fel,
      checkChip: async () => 'chip ok',
      loader: [],
      installAssets: [],
      brandingAssets: [],
      boot: async () => {},
      reconnectAskAfterMs: 10,
    },
    checkLayout: async () => 'layout ok',
    backup: {
      ...base.recipe.backup,
      isPatched: o.isPatchedThrows ? async () => { throw new Error('gunzip failed'); } : async () => false,
    },
    patchBoot: async () => new Uint8Array(64).fill(0x99),
    writesBeforeBoot: async () => [],
  };
  let attempts = 0;
  const session = new Session({
    recipe,
    frame: base,
    devices: {
      knownFastboot: async () => link,
      requestFastboot: async () => link,
      knownAdb: async () => undefined,
      requestAdb: async () => { throw new Error('no adb'); },
    },
    requestFel: async () => {
      if (o.cancelRetry && attempts++ > 0) throw new DOMException('Cancelled', 'NotFoundError');
      return loader;
    },
    asset: async () => new Uint8Array(),
    hasAsset: async () => false,
    backups: {
      save: async (meta, files) => { saved.push({ meta, files }); },
      files: async (meta) => saved.find((s) => s.meta.id === meta.id)?.files ?? [],
      original: async () => saved.find((s) => !s.meta.checkpoint && !s.meta.bootWasPatched)?.meta,
    },
    loadKey: async () => ({ publicKey: 'QAAAAtest', store: { generateKey: () => ({ buffer: new Uint8Array(), name: 't' }), iterateKeys: () => [] } }),
    sleep: async () => {},
    download: o.onDownload,
  });
  return { session, saved, base };
}

describe('early backup download and raw diagnostic dump (#2442)', () => {
  it('offers Download backup on Firing as soon as the current run saves its backup', async () => {
    const downloads: { name: string; blob: Blob }[] = [];
    const { session, base } = makeSession({ onDownload: (name, blob) => downloads.push({ name, blob }) });
    session.store.dispatch({ type: 'start', flow: 'install', now: Date.now() });
    const { rerender } = render(<Firing s={session.store.state} session={session} frame={base} />);
    expect(screen.queryByRole('button', { name: /Download backup/ })).toBeNull();

    const meta = { id: 'test-backup-20261215-000000', created: '2026-12-15T00:00:00Z', bootWasPatched: false, files: [{ part: 'boot', size: 64, sha256: 'a'.repeat(64) }] };
    session.store.dispatch({ type: 'backup', backup: meta });
    rerender(<Firing s={session.store.state} session={session} frame={base} />);
    const btn = screen.getByRole('button', { name: /Download backup/ });
    fireEvent.click(btn);
    await waitFor(() => expect(downloads).toHaveLength(1));
    expect(downloads[0]!.name).toBe('test-backup-20261215-000000.zip');
    session.close();
  });

  it('preserves a non-restorable raw diagnostic ZIP on Failure when isPatched throws, without saving for Undo', async () => {
    const downloads: { name: string; blob: Blob }[] = [];
    const { session, saved, base } = makeSession({ isPatchedThrows: true, onDownload: (name, blob) => downloads.push({ name, blob }) });
    await session.connectFel();
    expect(saved).toHaveLength(0);
    expect(session.store.state.screen).toBe('error');
    const fb = session.store.state.failure?.backup;
    expect(fb?.diagnostic).toBe(true);
    expect(session.store.state.failure?.diagnosis?.check).toBe('bootInspect');
    expect(fb?.name).toMatch(/-diagnostic-\d{8}-\d{6}\.zip$/);

    render(<Failure s={session.store.state} session={session} help={base.help} />);
    const btn = screen.getByRole('button', { name: /Download diagnostic ZIP/ });
    fireEvent.click(btn);
    await waitFor(() => expect(downloads).toHaveLength(1));
    const bytes = await new Promise<ArrayBuffer>((resolve, reject) => {
      const r = new FileReader();
      r.onload = () => resolve(r.result as ArrayBuffer);
      r.onerror = () => reject(r.error);
      r.readAsArrayBuffer(downloads[0]!.blob);
    });
    await expect(readBackupZip({ arrayBuffer: async () => bytes } as Blob)).rejects.toThrow(/cannot be used for Undo/);
    const parsed = await readNamedBackupZip({ arrayBuffer: async () => bytes } as Blob);
    expect(parsed.files.map((f) => f.filename).sort()).toEqual(
      base.recipe.backup.parts.map((p) => `${p}.img`).sort(),
    );
    expect(parsed.files.some((f) => f.filename === 'backup.json')).toBe(false);
    session.close();
  });

  it('drops a diagnostic download in flight when the session closes', async () => {
    const onDownload = vi.fn();
    const { session } = makeSession({ isPatchedThrows: true, onDownload });
    await session.connectFel();
    expect(session.store.state.failure?.backup?.diagnostic).toBe(true);
    const pending = session.downloadBackup();
    session.close();
    await pending;
    expect(onDownload).not.toHaveBeenCalled();
  });

  it('a cancelled retry does not inherit the diagnostic or finish the previous download', async () => {
    const onDownload = vi.fn();
    const { session } = makeSession({ isPatchedThrows: true, cancelRetry: true, onDownload });
    await session.connectFel();
    expect(session.store.state.failure?.backup?.diagnostic).toBe(true);
    const pending = session.downloadBackup();
    session.retryConnection();
    await session.connectFel();
    await pending;
    expect(session.store.state.screen).toBe('error');
    expect(session.store.state.failure?.backup).toBeUndefined();
    expect(session.store.state.failure?.diagnosis).toBeUndefined();
    expect(onDownload).not.toHaveBeenCalled();
    session.close();
  });

  it('keeps recovery first on a write failure before any progress, without carrying its report to a cancelled retry', async () => {
    const { session, base, saved } = makeSession({
      flash: async () => { throw new Error('transfer failed'); }, cancelRetry: true,
    });
    await session.connectFel();
    const state = session.store.state;
    expect(state.changed).toBe('written');
    expect(state.failure?.diagnosis?.check).toBe('flash');
    expect(state.failure?.wrote).toBe(true);
    expect(state.failure?.backup).toBeDefined();
    expect(saved).toHaveLength(1);
    render(<Failure s={state} session={session} frame={base} />);
    expect(screen.getByRole('button', { name: 'Undo install' }).className).toContain('ember');
    expect(screen.queryByRole('button', { name: 'Review check details' })).toBeNull();
    session.retryConnection();
    await session.connectFel();
    expect(session.store.state.failure?.backup).toBeUndefined();
    expect(session.store.state.failure?.diagnosis).toBeUndefined();
    expect(session.store.state.failure?.wrote).toBe(true);
    expect(saved).toHaveLength(1);
    session.close();
  });
});
