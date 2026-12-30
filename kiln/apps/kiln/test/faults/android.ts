import { appIsOn } from '@glassworks/app-adb/fakes';
import type { PanelShell } from '@glassworks/adb';
import type { KilnEntry } from '@glassworks/kiln-core';
import { FakePanel, UndoPanel } from '../../../../../frames/aqara-s1-plus/installer/test/fakes';
import { simulatedPanel } from '../../src/wizard/demo';
import { check, cuts, Recorder } from './recorder';

type Wizard = Extract<KilnEntry, { kind: 'wizard' }>;
const sleep = async () => {};
const step = () => {};

/** Start at the Android boundary, so replaying an APK copy doesn't reflash the OS. */
async function android(entry: Wizard, undo: boolean): Promise<PanelShell> {
  if (!entry.frame.usb) return undo ? new UndoPanel() : new FakePanel();
  if (entry.frame.recipe.backup.restoreBoot) {
    // Same Android responses as the Mirror 1.1 contract driver.
    const sim = simulatedPanel(entry, false, true, null);
    let home = '';
    return { ...sim, async run(cmd, signal) {
      if (/^pm (un)?install /.test(cmd)) return { out: 'Success', code: 0 };
      const on = appIsOn(cmd, entry.frame.appId.package);
      if (on) return on;
      if (cmd.startsWith('cmd package set-home-activity ')) home = cmd.split(' ').at(-1)!;
      if (cmd.startsWith('cmd package resolve-activity ')) return { out: home, code: 0 };
      return sim.run(cmd, signal);
    } };
  }
  const fakes = await import(`../../../../../frames/${entry.frame.id}/installer/test/fakes.ts`);
  const name = Object.keys(fakes).find(n => /^Fake.*Android$|^SimPanel$/.test(n));
  check(name, 'missing Android fixture');
  return new fakes[name]();
}

async function device(entry: KilnEntry, undo: boolean) {
  if (entry.kind === 'usb') {
    const { device, apk } = entry.sim.demo('run', { fast: true });
    return { panel: device, apk };
  }
  if (entry.kind === 'device') return { panel: await entry.sim.appDevice('run', { fast: true }), apk: entry.sim.apk() };
  const panel = await android(entry, undo);
  return { panel, apk: 'apk' in panel && panel.apk instanceof Uint8Array ? panel.apk : Uint8Array.of(1, 2, 3) };
}

async function apply(entry: KilnEntry, panel: PanelShell, apk: Uint8Array, undo: boolean) {
  if (entry.kind === 'wizard') {
    const { frame } = entry;
    if (undo) {
      const result = await frame.giveBack(panel, step);
      check(result.app !== 'running', result.note);
      return;
    }
    const opts = frame.appOptions({ clock24: true, keyboard: false }, () => true, step);
    await frame.recipe.setUp(panel, { ...Object(opts), sleep }, { asset: async () => apk, hasAsset: async () => false, step });
  } else {
    const app = entry.kind === 'device' ? entry.frame.appFlow : entry.frame;
    const options = { apk, sleep, onStep: step, onPhase: step, handoff: false };
    if (undo) await app.undo(panel, options);
    else await app.install(panel, options);
  }
}

export async function apps(entry: KilnEntry, undo: boolean) {
  async function run(rec: Recorder) {
    const { panel, apk } = await device(entry, undo);
    // S1 has dedicated provisioned and unprovisioned fixtures.
    if (undo && !(panel instanceof UndoPanel)) await apply(entry, panel, apk, false);
    let installed = undo;
    async function session(wire: Recorder) {
      const connection: PanelShell = {
        run: (cmd, signal) => wire.command(`adb ${cmd.split(' ').slice(0, 3).join(' ')}`, async () => {
          const result = await panel.run(cmd, signal);
          if (/^pm install /.test(cmd) && /Success/.test(result.out)) installed = true;
          if (/^pm uninstall /.test(cmd) && /Success/.test(result.out)) installed = false;
          if (entry.kind === 'wizard' && cmd === `pm disable-user --user 0 ${entry.frame.appId.package}` && !result.code) installed = false;
          return result;
        }),
        push: (path, data, mode, progress) => wire.command('adb push', () => panel.push(path, data, mode, progress),
          () => panel.push(path, data.slice(0, data.length >>> 1), mode)),
        ...(panel.openStream && { openStream: (service: string) => wire.command('adb open stream', () => panel.openStream!(service)) }),
        ...(panel.rebootToLoader && { rebootToLoader: () => wire.command('adb reboot loader', () => panel.rebootToLoader!()) }),
      };
      try { await apply(entry, connection, apk, undo); }
      catch (e) { if (!wire.hit) throw e; return; }
      check(installed !== undo, 'app state disagrees with completed recipe');
    }
    await rec.run(() => session(rec));
    rec.validate(rec.cut ? trace : undefined);
    if (rec.cut) await session(new Recorder());
    return rec.trace;
  }
  const trace = await run(new Recorder());
  check(trace.length, 'no Android commands');
  for (const cut of cuts(trace)) {
    try { await run(new Recorder(cut)); }
    catch (e) { throw new Error(`${entry.frame.id} app ${undo ? 'Undo' : 'install'} #${cut.at} ${trace[cut.at - 1]!.name} [${cut.fault}]: ${(e as Error).message}`, { cause: e }); }
  }
}
