import type { PanelShell } from '@glassworks/adb';
import type { DeviceEntry, FastbootLike, ImageRecipe, InPlaceSimDevice } from '@glassworks/kiln-core';
import { fakeJarBytes, SERVICES_PATH } from '@glassworks/lululemon-mirror-installer/fakes';
import { ImageSession, type ProgressMark } from '../../src/device/imageSession';
import { idbInPlaceStore } from '../../src/device/inPlace';
import { latestRestore } from '../latest-restore';
import { installFakeIdb } from '../../../../packages/kiln-core/test/fakeIdb';
import { check, cuts, equal, Recorder, type Cut } from './recorder';

const original = fakeJarBytes();
const changed = original.slice();
changed[0] = changed[0]! ^ 0xff; // the single-byte edit made by simInPlaceCode

class Device {
  readonly dev: InPlaceSimDevice;
  readonly parts = new Map<string, Uint8Array>();
  readonly torn = new Set<string>();
  readonly storeName: string;
  mark?: ProgressMark;
  booted = false;
  copied = false;
  checked = false;
  constructor(readonly entry: DeviceEntry, readonly recipe: ImageRecipe) {
    this.dev = entry.sim.inPlace!.device({});
    this.storeName = entry.frame.imageFlow.storage.inPlaceDb!;
  }

  get inPlace() { return this.recipe.mode === 'in-place'; }

  async assertBackup() {
    const kept = await latestRestore(idbInPlaceStore(this.storeName));
    check(kept && kept.files.some(f => equal(f.data, original)), 'missing or changed original system file');
    check(kept.files.some(f => f.filename.endsWith('.sparse')) && kept.files.some(f => f.filename === 'manifest.json'),
      'incomplete restore point');
  }

  fastboot(rec: Recorder, undo: boolean, noStartup: boolean): FastbootLike {
    const fb = this.inPlace ? this.dev.fastboot() : this.entry.sim.fastboot(this.entry.sim.systemBytes, { tick: async () => {} });
    const write = async (part: string, blob: Blob, half: boolean) => {
      if (this.inPlace && part === 'system') {
        rec.require(this.copied && this.checked, 'system write without verified restore point and downloaded copy');
        await this.assertBackup().catch(e => rec.require(false, e.message));
      }
      const bytes = new Uint8Array(await blob.arrayBuffer());
      const current = this.parts.get(part) ?? new Uint8Array(bytes.length);
      const result = new Uint8Array(bytes.length);
      result.set(current.subarray(0, bytes.length));
      result.set(half ? bytes.subarray(0, bytes.length >>> 1) : bytes);
      this.parts.set(part, result);
      if (half) this.torn.add(part);
      else this.torn.delete(part);
      this.booted = false;
      if (!half) await fb.flashBlob(part, blob);
      else if (this.inPlace && part === 'system') {
        // The simulated patch differs only at the first file byte. The first half of the
        // sparse write reaches it. Preserve the remaining file bytes from the device.
        const prior = await this.dev.adb().pull!(SERVICES_PATH);
        const target = undo ? original : changed;
        const start = Buffer.from(bytes).indexOf(target);
        check(start >= 0, 'sparse fixture has no complete file');
        const mid = bytes.length >>> 1;
        bytes.set(prior.subarray(mid - start), mid);
        await fb.flashBlob(part, new Blob([bytes]));
      }
    };
    return {
      getvar: n => rec.command(`getvar ${n}`, () => fb.getvar(n)),
      partitionSize: n => rec.command(`size ${n}`, () => fb.partitionSize(n)),
      flashBlob: async (part, blob) => {
        // The frame fake transfers each download in four pieces before flash commits it.
        const ram: Blob[] = [];
        for (let i = 0; i < 4; i++) {
          const chunk = blob.slice(i * blob.size / 4, (i + 1) * blob.size / 4);
          await rec.command(`download ${part} ${i + 1}`, async () => { ram.push(chunk); },
            async () => { ram.push(chunk.slice(0, chunk.size >>> 1)); });
        }
        await rec.command(`flash ${part}`, () => write(part, new Blob(ram), false), () => write(part, new Blob(ram), true));
      },
      reboot: () => rec.command('reboot', async () => {
        rec.require(!this.torn.size, 'restarted with incomplete writes');
        await fb.reboot();
        this.booted = !noStartup;
      }),
    };
  }
}

function shell(rec: Recorder, panel: PanelShell, onRead: () => void): PanelShell {
  return {
    run: (cmd, signal) => rec.command(`adb ${cmd.split(' ').slice(0, 2).join(' ')}`, () => panel.run(cmd, signal)),
    push: (path, data, mode) => rec.command('adb push', () => panel.push(path, data, mode),
      () => panel.push(path, data.slice(0, data.length >>> 1), mode)),
    pull: (path, opts) => rec.command('adb read system file', async () => {
      const data = await panel.pull!(path, opts);
      if (path === SERVICES_PATH && equal(data, changed)) onRead();
      return data;
    }),
    rebootToBootloader: () => rec.command('adb reboot bootloader', () => panel.rebootToBootloader!()),
    close: async () => {},
  };
}

async function until(s: ImageSession, ready: () => boolean) {
  if (ready()) return;
  await new Promise<void>(resolve => {
    const stop = s.subscribe(() => { if (ready()) { stop(); resolve(); } });
  });
}

async function attempt(d: Device, rec: Recorder, undo: boolean, noStartup = false, byHand = false) {
  const { entry, recipe, dev } = d;
  const sim = entry.sim.inPlace!;
  const store = idbInPlaceStore(d.storeName);
  const getRestore = store.getRestore;
  store.getRestore = async (s, digest) => {
    const got = await getRestore(s, digest);
    if (got?.some(f => equal(f.data, original))) d.checked = true;
    return got;
  };
  let readBack = false;
  const blob = async () => new Blob([new Uint8Array(64).fill(37)]);
  const image = new ImageSession({
    frame: { ...entry.frame, imageFlow: { ...entry.frame.imageFlow, inPlace: sim.code } },
    images: {
      download: async () => {}, fetch: async () => {}, check: async () => {}, discard: async () => {},
      build: async () => ({ system: await blob(), userdata: await blob() }),
      file: blob, wifi: blob, adbKey: blob, systemKey: blob,
    },
    refract: 'https://example.invalid',
    requestFastboot: async () => d.fastboot(rec, undo, noStartup),
    requestAdb: async () => {
      check(d.booted, 'Android has not started');
      return shell(rec, d.inPlace ? dev.adb() : entry.sim.firstStart({}), () => { readBack = true; });
    },
    adbKey: () => 'QAAAA test', apk: () => entry.sim.apk(), sleep: async () => {}, simulated: true,
    secret: () => new Uint8Array(32), inPlaceStore: store,
    agentFetch: (input, init) => rec.command('agent fetch', () => dev.fetch(input, init)),
    localNetworkPermission: async () => 'granted',
    progress: {
      get: () => structuredClone(d.mark),
      set: mark => {
        const error = rec.storage(`sessionStorage ${mark?.at ?? 'clear'}`);
        if (!error) d.mark = structuredClone(mark); // sessionProgress treats storage as best effort
      },
    },
  });
  const state = image.get;
  if (undo) {
    if (state().screen !== 'undo') await image.startUndo();
    else await until(image, () => !!state().undo?.source || !!state().undo?.error);
    check(state().undo?.source === 'browser', 'restore point missing on reopen');
    if (byHand) image.undoByHand();
    else {
      await image.undoRestart();
      if (state().undo?.at !== 'fastboot') return false;
    }
    await image.undoFlash();
    if (noStartup) check(!d.booted && state().undo?.at === 'startup', 'expected the original start screen check');
    // Simulate the owner confirming only after the device has actually started.
    if (d.booted && state().undo?.at === 'startup') image.confirmUndoStartup();
    if (state().undo?.at === 'done') {
      check(d.booted, 'Done without observed stock startup');
      check(equal(await dev.adb().pull!(SERVICES_PATH), original), 'Done with changed system file');
      await d.assertBackup();
      return true;
    }
    return false;
  }
  image.continueResume();
  if (state().screen === 'choose') {
    if (recipe.community) image.showCommunity(true);
    image.pick(recipe.id);
    image.choose();
    if (!d.inPlace) await image.download();
    image.toFastboot();
    await image.connectFastboot();
    if (state().screen !== 'confirm') return false;
    image.understand(true);
    await image.flash();
  }
  if (state().screen === 'receive') await image.receiveWifi();
  if (state().screen === 'fastboot' && state().round === 2) {
    await image.connectFastboot();
    if (state().screen === 'working' || state().screen === 'restore-point') {
      await until(image, () => state().screen === 'error' || ['ready', 'error'].includes(state().restorePoint?.status ?? ''));
    }
  }
  if (state().restorePoint?.status === 'ready') {
    if (!state().restorePoint?.downloaded) {
      await image.restoreZip();
      d.copied = true;
      await image.confirmCopy();
    }
    await image.continueInstall();
  }
  if (state().screen === 'adb') await image.connectAdb();
  const success = !!state().firstBoot || state().screen === 'done';
  if (!success && !rec.hit) throw new Error(`stopped at ${state().screen}: ${state().error ?? state().connectError ?? state().restorePoint?.error ?? state().receive?.error ?? state().log.at(-1)}`);
  if (success) {
    check(d.booted, 'install finished without reboot');
    for (const s of recipe.steps) if (s.do === 'flash') check(d.parts.has(s.partition), `missing ${s.partition}`);
    if (d.inPlace) {
      check(readBack, 'no read-back of changed system file');
      check(equal(await dev.adb().pull!(SERVICES_PATH), changed), 'wrong installed system file');
    }
  }
  return success;
}

export async function images(entry: DeviceEntry, recipe: ImageRecipe, undo: boolean, noStartup = false) {
  async function run(cut?: Cut) {
    const { fake, restore } = installFakeIdb();
    try {
      const d = new Device(entry, recipe);
      if (undo) check(await attempt(d, new Recorder(), false), 'failed to prepare Undo');
      const rec = new Recorder(cut);
      rec.observe(fake);
      const ok = await rec.run(() => attempt(d, rec, undo, noStartup));
      rec.validate(cut ? trace : undefined);
      if (noStartup) {
        check(rec.trace.some(step => step.name === 'reboot') && !ok, 'expected a restart request without completed Undo');
        return rec.trace;
      }
      if (!cut) check(ok, 'clean run failed');
      else {
        if (d.inPlace && d.parts.has('system')) await d.assertBackup();
        if (d.mark?.at === 'staged' && !d.dev.staged()) await d.dev.fastboot().reboot();
        const retry = new Recorder();
        retry.observe(fake);
        // If a best-effort save failed but setup completed, the next session
        // can use the original restore point instead of staging a second install.
        check(await attempt(d, retry, undo || !!ok && d.inPlace, false, true), 'new session did not finish');
        retry.validate();
      }
      return rec.trace;
    } finally { restore(); }
  }
  const trace = await run();
  if (noStartup) return;
  for (const cut of cuts(trace)) {
    try { await run(cut); }
    catch (e) { throw new Error(`${entry.frame.id} ${recipe.id} ${undo ? 'Undo' : 'install'} #${cut.at} ${trace[cut.at - 1]!.name} [${cut.fault}]: ${(e as Error).message}`, { cause: e }); }
  }
}
