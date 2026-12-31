// @vitest-environment jsdom
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { FakeAndroid } from '@glassworks/generic-android-installer/fakes';
import { kilnFrame as android } from '@glassworks/generic-android-installer/kiln';
import { kilnFrame as fire } from '@glassworks/amazon-fire-tablet-installer/kiln';
import { FakeMirror } from '@glassworks/lululemon-mirror-installer/fakes';
import { kilnFrame as rock } from '@glassworks/sonoff-nspanel-pro-120-installer/kiln';
import { mirrorFrame } from './mirror-frame';
import { frame as s1 } from './s1-frame';
import { AppSession } from '../src/device/appSession';
import { UsbSession } from '../src/device/usbSession';
import { Session } from '../src/wizard/session';
import { initial, undoDone } from '../src/wizard/state';
import { shareInstalls } from '../src/report/installs';
import { UndoMeasurement } from '../src/report/undo';

const sent: Record<string, unknown>[] = [];

beforeEach(() => {
  localStorage.clear();
  sent.length = 0;
  vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev', search: '' });
  vi.stubGlobal('fetch', (_url: string, init: RequestInit) => {
    sent.push(JSON.parse(String(init.body)));
    throw Error('offline');
  });
});
afterEach(() => { vi.restoreAllMocks(); vi.unstubAllGlobals(); localStorage.clear(); });

function session(frame = s1, original = vi.fn()) {
  const s = new Session({
    frame, recipe: frame.recipe, requestFel: vi.fn(), asset: vi.fn(), hasAsset: vi.fn(),
    backups: { save: vi.fn(), original, files: vi.fn() },
    loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
    devices: { knownFastboot: vi.fn(), requestFastboot: vi.fn(), knownAdb: vi.fn(), requestAdb: vi.fn() },
  }, initial('undo'));
  return s;
}

it.each([s1, rock])('counts verified recovery on $id separately and omits backup metadata', async (frame) => {
  const s = session(frame);
  await s.openUndo();
  s.store.dispatch({ type: 'undo', patch: { source: 'file', file: 'private.zip', ready: true, skipped: true, depth: frame === rock ? 'keep' : 'factory' } });
  s.store.dispatch({ type: 'start', flow: 'undo', now: Date.now() });
  s.store.dispatch({ type: 'done', done: undoDone(s.store.state.undo, frame) });
  s.close();
  await Promise.resolve();
  expect(sent).toEqual([{ frame: frame.id, flow: 'undo', result: 'success', last: 'restored', step: 'done',
    choice: frame === rock ? 'keep' : 'factory', source: 'file', skippedRemove: true, radio: 'skipped',
    check: 'readBack', startup: 'unchecked' }]);
});

it.each([
  [{ giveBackStarted: true }, 'unconfirmed'],
  [{ giveBackStarted: true, controllerRestored: true }, 'restored'],
  [{ appsBack: true }, 'restored'],
  [{ resumingInterrupted: true }, 'unconfirmed'],
  [{ resetWaiting: true }, 'skipped'],
] as const)('reports the radio outcome on the final screen for %j', async (patch, radio) => {
  const s = session();
  await s.openUndo();
  s.store.dispatch({ type: 'undo', patch });
  s.store.dispatch({ type: 'start', flow: 'undo', now: Date.now() });
  s.store.dispatch({ type: 'done', done: undoDone(s.store.state.undo, s1) });
  s.close();
  await Promise.resolve();
  expect(sent).toEqual([expect.objectContaining({ result: 'success', radio })]);
});

it.each([false, true])('keeps the controller result on a stop during removal (restored = %s)', async restored => {
  const s = session();
  await s.openUndo();
  s.store.dispatch({ type: 'go', screen: 'undo-remove', flow: 'undo' });
  s.store.dispatch({ type: 'undo', patch: { giveBackStarted: true, controllerRestored: restored } });
  s.close();
  await Promise.resolve();
  expect(sent).toEqual([expect.objectContaining({ result: 'abandoned', last: 'written', radio: restored ? 'restored' : 'unconfirmed' })]);
});

it('keeps an unknown failure and its original message', async () => {
  const u = new UndoMeasurement();
  u.begin(rock.id, 'restore');
  u.fail(new Error('future error'), {}, 'futureCode');
  await Promise.resolve();
  expect(sent).toEqual([expect.objectContaining({ result: 'failure', reason: 'other', detail: 'Error: future error' })]);
});

it('counts each failed browser listing once, even on retry', async () => {
  const s = session(s1, vi.fn().mockRejectedValue(new Error('browser storage unavailable')));
  await s.openUndo();
  await s.undoFromBrowser();
  s.close();
  await Promise.resolve();
  const failed = expect.objectContaining({ result: 'failure', step: 'backup', reason: 'backupVerify', detail: 'Error: browser storage unavailable' });
  expect(sent).toEqual([failed, failed]);
});

it('counts closing the ADB picker as leaving Undo', async () => {
  const u = new UndoMeasurement();
  u.begin(rock.id, 'remove');
  u.fail(new Error('no panel selected'));
  await Promise.resolve();
  expect(sent).toEqual([expect.objectContaining({ result: 'abandoned', reason: 'usbNotPicked' })]);
});

it('a broken browser backup reports the original error without its id, date or digest', async () => {
  const id = 'example-backup-20261202-090000', created = '2026-12-02T09:00:00Z';
  const s = new Session({
    frame: s1, recipe: s1.recipe, requestFel: vi.fn(), asset: vi.fn(), hasAsset: vi.fn(),
    backups: { save: vi.fn(), original: async () => ({ id, created, bootWasPatched: false, files: [] }),
      files: async () => { throw new Error('backup ' + id + ' ' + created + ' lost boot ' + 'ab'.repeat(32)); } },
    loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
    devices: { knownFastboot: vi.fn(), requestFastboot: vi.fn(), knownAdb: vi.fn(), requestAdb: vi.fn() },
  }, initial('undo'));
  await s.openUndo();
  s.close();
  await Promise.resolve();
  expect(sent).toEqual([expect.objectContaining({ result: 'failure', step: 'backup', source: 'browser',
    detail: 'Error: backup <backup> <backup> lost boot <digest>' })]);
});

it.each([android, fire])('$id Undo runs exactly the same commands with sharing off, even when stats throw', async (frame) => {
  const run = async (share: boolean) => {
    shareInstalls(share);
    const panel = new FakeAndroid({ installed: 700, ...(frame === fire && { manufacturer: 'Amazon', model: 'KFTUWI', release: '11', sdk: 30, hardware: 'mt8186' }) });
    const calls = vi.spyOn(panel, 'run');
    const s = new UsbSession({ frame, findUsb: vi.fn(), connect: async () => panel, sleep: async () => {} }, true);
    s.setFlow('undo');
    await s.connect();
    expect(s.state.screen, s.state.error).toBe('done');
    s.close();
    return calls.mock.calls.map(([cmd]) => cmd);
  };
  const first = await run(false);
  expect(sent).toEqual([]);
  expect(await run(true)).toEqual(first);
  // This fake Android cannot confirm the Fire launcher settings. The app was removed before that check.
  const outcome = frame === fire ? { step: 'remove', result: 'failure', reason: 'verify', last: 'written' }
    : { step: 'done', result: 'success', check: 'removed' };
  expect(sent).toEqual([expect.objectContaining({ frame: frame.id, flow: 'undo', ...outcome })]);
});

it('uses the adb-only result and never waits for the stats endpoint', async () => {
  const panel = new FakeMirror({ installed: 600, kiosk: 'none' });
  const s = new AppSession({ frame: mirrorFrame, connect: async () => panel, sleep: async () => {} }, true);
  await s.connect();
  await s.undo();
  expect(s.state.screen).toBe('done');
  expect(sent).toEqual([expect.objectContaining({ flow: 'undo', check: 'removed', result: 'success' })]);
});

it('does not lose a verified backup when a device connects or a step starts again', async () => {
  const u = new UndoMeasurement();
  u.begin(rock.id, 'backup');
  u.progress('backup', 'backup');
  u.progress('recovery', 'none');
  u.progress('restore', 'connected');
  u.fail(new Error('restore refused'));
  await Promise.resolve();
  expect(sent).toEqual([expect.objectContaining({ step: 'restore', last: 'backup' })]);
});

it('keeps an earlier write visible on failure and counts retries and exits just once', async () => {
  const u = new UndoMeasurement();
  u.begin(rock.id, 'backup');
  u.progress('restore', 'written', { source: 'browser', choice: 'keep' });
  u.progress('verify', 'connected');
  u.fail(new Error('backup test-file.zip read failed'), { backupNames: ['test-file.zip'] });
  u.finish('readBack');
  u.begin(rock.id, 'recovery');
  window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true }));
  window.dispatchEvent(new PageTransitionEvent('pagehide'));
  u.leave();
  u.begin(s1.id, 'remove');
  u.leave();
  await Promise.resolve();
  expect(sent).toEqual([
    expect.objectContaining({ flow: 'undo', result: 'failure', step: 'verify', last: 'written', detail: 'Error: backup <backup> read failed' }),
    expect.objectContaining({ flow: 'undo', result: 'abandoned', step: 'recovery', reason: 'tabClosed' }),
    expect.objectContaining({ flow: 'undo', result: 'abandoned', step: 'remove', reason: 'leftFlow' }),
  ]);
});

it('respects opting out before, during and just after a stop, demo mode and broken storage', async () => {
  const u = new UndoMeasurement();
  shareInstalls(false);
  u.begin(rock.id, 'remove');
  u.fail(Error('private'));
  shareInstalls(true);
  u.begin(rock.id, 'remove');
  shareInstalls(false);
  shareInstalls(true);
  u.fail(Error('private'));
  u.begin(rock.id, 'remove', true);
  u.finish('removed');
  u.begin(rock.id, 'remove');
  u.fail(Error('private'));
  shareInstalls(false);
  await Promise.resolve();
  vi.stubGlobal('localStorage', { getItem() { throw Error('blocked'); } });
  u.begin(rock.id, 'remove');
  u.leave();
  expect(sent).toEqual([]);
});
