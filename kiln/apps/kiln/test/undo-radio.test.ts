import { describe, expect, it, vi } from 'vitest';
import { kilnFrame as pro120 } from '@glassworks/sonoff-nspanel-pro-120-installer/kiln';
import { kilnSim as sim120 } from '@glassworks/sonoff-nspanel-pro-120-installer/sim';
import { kilnFrame as gen2 } from '@glassworks/sonoff-nspanel-pro-gen2-installer/kiln';
import { kilnSim as simGen2 } from '@glassworks/sonoff-nspanel-pro-gen2-installer/sim';
import { bootV0 } from '@glassworks/sonoff-nspanel-pro-120-installer/fakes';
import { backupFile } from '@glassworks/kiln-core';
import { demoBootImage } from '../src/wizard/demo';
import { Session } from '../src/wizard/session';
import { undoDone } from '../src/wizard/state';

describe.each([{ frame: pro120, sim: sim120 }, { frame: gen2, sim: simGen2 }])('$frame.id Android removal', ({ frame, sim }) => {
  it.each([true, false])('carries skipped work through recovery (skip = %s)', async skip => {
    const giveBack = vi.fn(async () => ({ app: 'removed' as const, note: '' }));
    const boot = frame === pro120 ? bootV0(64 << 10) : demoBootImage(64 << 10);
    const files = await Promise.all(sim.recipe.backup.parts.map(part => backupFile(part, part === 'boot' ? boot : new Uint8Array(4096))));
    const meta = { id: 'test-backup', created: '', bootWasPatched: false, firmware: '4.5.80',
      files: files.map(f => ({ part: f.part, size: f.data.length, sha256: f.sha256 })) };
    const requestAdb = vi.fn(async () => ({ run: vi.fn(), push: vi.fn() }));
    const s = new Session({
      frame: { ...frame, giveBack }, recipe: sim.recipe, requestFel: vi.fn(), asset: vi.fn(), hasAsset: vi.fn(),
      backups: { save: vi.fn(), original: async () => meta, files: async () => files },
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      devices: { knownFastboot: vi.fn(), requestFastboot: vi.fn(), knownAdb: vi.fn(), requestAdb },
    });
    await s.openUndo();
    await s.undoContinue();
    if (skip) await s.undoSkipRemove();
    else await s.undoRemove();
    expect(s.store.state.screen, JSON.stringify(s.store.state.undo.note)).toBe('connect');
    expect(requestAdb).toHaveBeenCalledTimes(skip ? 0 : 1);
    expect(giveBack).toHaveBeenCalledTimes(skip ? 0 : 1);
    s.store.dispatch({ type: 'start', flow: 'undo', now: Date.now() });
    s.store.dispatch({ type: 'done', done: undoDone(s.store.state.undo, frame) });
    expect(!!s.store.state.done?.radioWarning).toBe(skip);
    expect(s.store.state.done?.body).toBe(frame.undo[skip ? 'factory' : 'keep'].restored);
    s.close();
  });
});
