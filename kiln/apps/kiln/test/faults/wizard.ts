import type { AdbKey } from '@glassworks/adb';
import type { KilnFrame } from '@glassworks/kiln-core';
import { Session } from '../../src/wizard/session';
import { initial } from '../../src/wizard/state';
import { installFakeIdb, type FakeIndexedDB } from '../../../../packages/kiln-core/test/fakeIdb';
import { clone, Disk, Panel, type Fixture, type Flow, type Parts } from './panel';
import { check, cuts, Recorder, type Cut, type Step } from './recorder';

async function attempt(p: Panel, frame: KilnFrame, checkUndoOnly = false) {
  const { rec, disk, fixture, flow, backups } = p;
  const install = flow === 'install';
  if (!checkUndoOnly) disk.mode = 'recovery';
  const { loader, installer } = fixture.connect(p);
  let firmware: Promise<void> | undefined;
  const saveFirmware = backups.setFirmware.bind(backups);
  backups.setFirmware = (id, version) => firmware = saveFirmware(id, version);
  const session = new Session({
    frame, recipe: fixture.recipe(), backups,
    asset: async n => fixture.asset?.(n) ?? new Uint8Array(4096),
    hasAsset: async () => false,
    loadKey: async () => ({ publicKey: 'QAAAA test' }) as AdbKey,
    requestFel: async () => loader,
    sleep: ms => ms === 1000 ? new Promise(() => {}) : Promise.resolve(),
    devices: {
      knownFastboot: async () => undefined, requestFastboot: installer,
      knownAdb: async () => undefined,
      requestAdb: () => rec.command('connect Android', async () => {
        check(disk.mode === 'android', 'Android did not restart');
        return {
          run: async cmd => rec.command(cmd, async () => ({ out: '1', code: 0 })),
          push: async () => {},
        };
      }),
    },
  }, initial(install ? 'install' : 'undo'));
  session.asks.open = (_, action) => action();
  const state = session.store.get;
  const finished = new Promise<void>(resolve => {
    session.store.subscribe(() => {
      if (state().screen === 'error' || state().screen === 'done' || state().setup.phase === 'settings') resolve();
    });
  });
  try {
    if (!install) {
      await session.openUndo();
      check(state().undo.ready, 'Undo lost the stock backup');
      const selected = state().undo.selectedId;
      if (selected) check(p.saved.has(selected), 'Undo selected an incomplete or changed stock backup');
      if (checkUndoOnly) return { success: true, message: '' };
      // The Android cleanup has completed. Enter recovery with the selected depth.
      session.store.dispatch({ type: 'undo', patch: { depth: flow, appsBack: true } });
      await session.undoContinue();
      check(state().screen === 'connect', 'Undo refused a verified backup');
    }
    await session.connectFel();
    await finished;
    await firmware?.catch(() => {}); // metadata is best effort, but part of the trace
    const success = install ? state().setup.phase === 'settings' : state().screen === 'done';
    return { success, message: state().failure?.body ?? state().log.at(-1) };
  } finally { session.close(); }
}

interface Start {
  parts: Parts;
  db: FakeIndexedDB;
}

/** Snapshot only durable rows, never a transaction, a device handle or a Session. */
function restoreRows(from: FakeIndexedDB, to: FakeIndexedDB) {
  for (const [name, data] of from.dbs) to.dbs.set(name, {
    stores: new Map([...data.stores].map(([key, store]) => [key, { ...store, rows: new Map(store.rows) }])),
    writeTail: new Map(),
  });
}

export async function run(frame: KilnFrame, fixture: Fixture, flow: Flow, start?: Start,
  replay?: { cut: Cut; trace: Step[]; expected: Parts }, retry: Flow = flow) {
  const { fake, restore } = installFakeIdb();
  try {
    if (start) restoreRows(start.db, fake);
    const disk = new Disk(clone(start?.parts ?? fixture.stock));
    const rec = new Recorder(replay?.cut);
    const first = new Panel(fixture, frame, disk, rec, flow);
    if (start && first.plan.restoreBoot) disk.slot = 'b';
    rec.observe(fake);
    const result = await rec.run(() => attempt(first, frame));
    rec.validate(replay?.trace);
    if (!replay) check(result?.success, `baseline stopped: ${result?.message}, ${rec.trace.at(-1)?.name}`);
    // Preserve the first session's verdict even if reconnecting repairs the panel.
    let firstError;
    try { first.assertState(!!result?.success, replay?.expected); }
    catch (e) { firstError = e; }
    if (replay) {
      if (replay.cut.fault === 'power') disk.mode = 'off';
      const next = new Recorder();
      next.observe(fake);
      const second = new Panel(fixture, frame, disk, next, retry);
      for (const id of first.saved) second.saved.add(id);
      const recovered = await attempt(second, frame);
      next.validate();
      second.assertState(recovered.success, retry === flow ? replay.expected : undefined);
      if (!recovered.success) {
        check(!second.writes, `retry wrote before refusing: ${recovered.message}`);
        check(/pending recovery|already.*reset|erase.*start/i.test(recovered.message ?? ''), `unexplained refusal: ${recovered.message}`);
      }
      for (const id of first.saved) {
        const meta = (await second.backups.list()).find(m => m.id === id);
        check(meta, 'original backup overwritten');
        second.saved.delete(id);
        await second.backups.files(meta);
        check(second.saved.has(id), 'saved stock backup changed');
      }
      // A retry can save a second snapshot of a half-installed device. Exercise
      // the actual chooser as well as checking the original record by id.
      if (retry === 'install' && first.saved.size && recovered.success) {
        const chooser = new Panel(fixture, frame, disk, new Recorder(), 'keep');
        await attempt(chooser, frame, true);
        check(!chooser.writes, 'opening Undo wrote to the panel');
      }
    }
    if (firstError) throw firstError;
    return { parts: disk.parts, db: fake, trace: rec.trace, checkpoint: first.checkpointAtFirstWrite };
  } finally { restore(); }
}

export async function sweep(frame: KilnFrame, fixture: Fixture, flow: Flow, installed?: Start, rebootOnly = false) {
  const clean = await run(frame, fixture, flow, installed);
  const { trace } = clean;
  check(trace.some(s => s.kind === 'chunk'), 'empty wire trace');
  for (const cut of cuts(trace)) {
    // The RAM helper's lost reboot request has its own expected-failure test.
    const helperRestart = !!frame.recipe.backup.restoreBoot && flow === 'keep'
      && trace[cut.at - 1]!.name === 'reboot' && cut.fault === 'before';
    if (rebootOnly !== helperRestart) continue;
    try {
      await run(frame, fixture, flow, installed, { cut, trace, expected: clean.parts });
    } catch (e) {
      throw new Error(`${frame.id} ${flow} #${cut.at} ${trace[cut.at - 1]!.name} [${cut.fault}]: ${(e as Error).message}`, { cause: e });
    }
  }
  return clean;
}
