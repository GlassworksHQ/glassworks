import { describe, expect, it } from 'vitest';
import { LauncherError, type GiveBackResult } from '@glassworks/kiln-core';
import { kilnFrame as gen2 } from '@glassworks/sonoff-nspanel-pro-gen2-installer/kiln';
import { kilnSim as simGen2 } from '@glassworks/sonoff-nspanel-pro-gen2-installer/sim';
import { demoSession, enterDemo } from '../src/wizard/demo';

describe('Gen 2 launcher status in the session', () => {
  it.each([
    { app: 'removed', launcher: 'enabled' },
    { app: 'disabled', launcher: 'unconfirmed' },
    { app: 'running', launcher: 'not-tried', adminRetained: true },
  ] satisfies Omit<GiveBackResult, 'note'>[])('keeps the $app outcome after the Android step', async (result) => {
    const demo = { frame: { ...gen2, giveBack: async () => ({ ...result, note: '' }) }, sim: simGen2 };
    const s = demoSession(demo, 'undo-remove');
    await enterDemo(s, demo, 'undo-remove');
    await s.undoRemove();
    const u = s.store.state.undo;
    expect(u.giveBackStarted).toBe(true);
    if (result.app === 'running') {
      expect(s.store.state.screen).toBe('undo-remove');
      expect(u.note?.sub).toContain('didn’t try to enable eWeLink');
    } else {
      expect(s.store.state.screen).toBe('connect');
      expect(u.removal?.title).toContain(result.app);
      await s.openUndo();
      expect(s.store.state.undo.removal).toEqual(u.removal);
    }
    s.close();
  });

  it('keeps a failed launcher step on Remove and reports what happened first', async () => {
    const demo = { frame: { ...gen2, giveBack: async () => { throw new LauncherError('disabled', new Error('USB disconnected')); } }, sim: simGen2 };
    const s = demoSession(demo, 'undo-remove');
    await enterDemo(s, demo, 'undo-remove');
    await s.undoRemove();
    expect(s.store.state.screen).toBe('undo-remove');
    expect(s.store.state.undo.note).toMatchObject({ kind: 'err', title: 'Glassworks is disabled but still installed', sub: expect.stringContaining('Reconnect and try again') });
    s.close();
  });
});
