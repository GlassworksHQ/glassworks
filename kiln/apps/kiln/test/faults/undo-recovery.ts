import type { AdbKey } from '@glassworks/adb';
import { bootImage, pattern } from '@glassworks/bootpatch/synth';
import { BackupRefused, LOADER_KEPT, LOADER_PUT_BACK, type KilnFrame } from '@glassworks/kiln-core';
import { installFakeIdb } from '../../../../packages/kiln-core/test/fakeIdb';
import { Session } from '../../src/wizard/session';
import { initial } from '../../src/wizard/state';
import { clone, Disk, Panel } from './panel';
import { check, equal, Recorder } from './recorder';
import { rockusb } from './rockusb';
import { run } from './wizard';

const BOOT_SECTORS = 1024; // 512 KiB = 8 blocks of 64 KiB
const BOOT_BYTES = BOOT_SECTORS * 512;
const BLK = 65_536;

/** Compute AOSP mkbootimg SHA-256 boot id over the header-version blocks and stamp it at offset 576. */
async function stampSha256BootId(img: Uint8Array, version: 0 | 2, blocks: Uint8Array[]): Promise<Uint8Array> {
  const out = img.slice();
  const layout = version === 0 ? blocks.slice(0, 3) : blocks;
  const parts: Uint8Array[] = [];
  for (const b of layout) {
    const size = new Uint8Array(4);
    new DataView(size.buffer).setUint32(0, b.length, true);
    parts.push(b, size);
  }
  const all = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
  let p = 0;
  for (const part of parts) { all.set(part, p); p += part.length; }
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', all));
  out.fill(0, 576, 576 + 32);
  out.set(digest, 576);
  return out;
}

async function makeBootImages(version: 0 | 2) {
  const kernel = pattern(200_000, 31);
  const otherKernel = pattern(200_000, 77);
  const stockRamdisk = pattern(8192, 32);
  const patchedRamdisk = pattern(12288, 33);
  const second = pattern(40_000, 34);
  const dtb = version === 2 ? pattern(40_000, 35) : new Uint8Array(0);
  const empty = new Uint8Array(0);

  const stockRaw = bootImage({
    version, pageSize: 2048, size: BOOT_BYTES, id: 'sha256',
    kernel, ramdisk: stockRamdisk, second, ...(version === 2 ? { dtb } : {}),
  });
  const patchedRaw = bootImage({
    version, pageSize: 2048, size: BOOT_BYTES, id: 'sha256',
    kernel, ramdisk: patchedRamdisk, second, ...(version === 2 ? { dtb } : {}),
  });
  const otherRaw = bootImage({
    version, pageSize: 2048, size: BOOT_BYTES, id: 'sha256',
    kernel: otherKernel, ramdisk: stockRamdisk, second, ...(version === 2 ? { dtb } : {}),
  });
  return {
    stock: await stampSha256BootId(stockRaw, version, [kernel, stockRamdisk, second, empty, dtb]),
    patched: await stampSha256BootId(patchedRaw, version, [kernel, patchedRamdisk, second, empty, dtb]),
    other: await stampSha256BootId(otherRaw, version, [otherKernel, stockRamdisk, second, empty, dtb]),
  };
}

/**
 * Verifies every recovery-kept Undo fault case for a loader-writing RockUSB frame:
 * 1. Cut during boot write -> reload -> stop -> Continue on open link -> Done (panel refuses Loader if Copy A is stock & boot is broken).
 * 2. Cut -> other browser (empty localStorage, no fingerprint) -> stop keeping temporary loader -> two-step override on open link -> Done.
 * 3. Cut -> reload -> stop -> close tab while asking -> nothing written, temporary loader stays -> new visit enters Loader without cold entry -> Done.
 * 4. Another healthy panel (stock Copy A + different valid firmware) -> restores stock Copy A and reboots normally.
 */
export async function undoLoaderRecoveryFaults(frame: KilnFrame): Promise<void> {
  const version: 0 | 2 = frame.id === 'sonoff-nspanel-pro-120' ? 0 : 2;
  const boots = await makeBootImages(version);
  const fixture = await rockusb(frame, { bootSectors: BOOT_SECTORS, boot: { stock: boots.stock, patched: boots.patched } });
  const copyName = fixture.copy;
  check(copyName, `${frame.id}: expected dual-copy loader fixture`);
  const copy: string = copyName;
  const stockCopy = fixture.stock.get(copy)!;

  // Baseline install produces a real saved stock backup in fake IndexedDB and a patched panel disk.
  const installed = await run(frame, fixture, 'install');

  const halfBoot = boots.patched.slice();
  halfBoot.set(boots.stock.subarray(0, 3 * BLK), 0);
  halfBoot.fill(0xee, 3 * BLK, 4 * BLK);

  async function setupEnv(initialParts = installed.parts) {
    const { fake, restore } = installFakeIdb();
    for (const [name, data] of installed.db.dbs) {
      fake.dbs.set(name, {
        stores: new Map([...data.stores].map(([k, store]) => [k, { ...store, rows: new Map(store.rows) }])),
        writeTail: new Map(),
      });
    }
    const disk = new Disk(clone(initialParts));
    const storageMap = new Map<string, string>();
    const makeStorage = (map: Map<string, string>): Pick<Storage, 'getItem' | 'setItem' | 'removeItem'> => ({
      getItem: (k) => map.get(k) ?? null,
      setItem: (k, v) => { map.set(k, v); },
      removeItem: (k) => { map.delete(k); },
    });

    let requestFelCalls = 0;
    const makeSession = (opts: {
      storage: Map<string, string>;
      flow?: 'install' | 'undo';
      cutFirstBootWrite?: boolean | 'before-progress';
      failInstall?: 'bootInspect' | 'backupSave' | 'appDownload';
    }) => {
      const flowKind = opts.flow ?? 'undo';
      const rec = new Recorder();
      const panel = new Panel(fixture, frame, disk, rec, flowKind === 'install' ? 'install' : 'keep');
      let dropNextBoot: boolean | 'before-progress' = opts.cutFirstBootWrite ?? false;
      let conn: ReturnType<typeof fixture.connect> | undefined;
      const openInstaller = async () => {
        const link = await (conn ?? fixture.connect(panel)).installer();
        const origFlash = link.flashVerified.bind(link);
        link.flashVerified = async (part, data, onProgress) => {
          if (dropNextBoot && part === 'boot') {
            const mode = dropNextBoot;
            dropNextBoot = false;
            if (mode !== 'before-progress') {
              onProgress?.('write', 4 * BLK - 1024, data.length);
            }
            disk.parts.get('boot')!.set(halfBoot);
            throw new DOMException('The device was disconnected', 'NetworkError');
          }
          return origFlash(part, data, onProgress);
        };
        return link;
      };
      const baseRecipe = fixture.recipe();
      const recipe = opts.failInstall === 'bootInspect'
        ? { ...baseRecipe, backup: { ...baseRecipe.backup, isPatched: async () => { throw new Error('corrupt ramdisk'); } } }
        : baseRecipe;
      const backups = opts.failInstall === 'backupSave'
        ? {
          save: async (m: Parameters<typeof panel.backups.save>[0], f: Parameters<typeof panel.backups.save>[1]) => {
            if (!m.checkpoint) throw new DOMException('Quota exceeded', 'QuotaExceededError');
            return panel.backups.save(m, f);
          },
          original: () => panel.backups.original(),
          files: (m: Parameters<typeof panel.backups.files>[0]) => panel.backups.files(m),
          file: (m: Parameters<typeof panel.backups.file>[0], p: string) => panel.backups.file(m, p),
          list: () => panel.backups.list(),
        }
        : panel.backups;
      const session = new Session({
        frame,
        recipe,
        backups,
        interruptedStorage: makeStorage(opts.storage),
        fetchAhead: opts.failInstall === 'appDownload' ? () => Promise.reject(new Error('HTTP 503')) : undefined,
        asset: async (n) => fixture.asset?.(n) ?? new Uint8Array(4096),
        hasAsset: async () => false,
        loadKey: async () => ({ publicKey: 'QAAAA test' }) as AdbKey,
        requestFel: async () => {
          requestFelCalls++;
          const bootNow = disk.parts.get('boot')!;
          const bootHealthy = equal(bootNow, boots.stock) || equal(bootNow, boots.patched) || equal(bootNow, boots.other);
          const hasStockLoader = equal(disk.parts.get(copy)!, stockCopy);
          // Realistic hardware gate: if Copy A went back to stock while boot is half-written,
          // Android cannot start and autoLoader is gone, so Loader cannot be reached without a hardware resistor!
          check(!hasStockLoader || bootHealthy, 'panel cannot enter Loader without cold entry: Copy A is stock and boot is broken');
          disk.mode = 'recovery';
          conn = fixture.connect(panel);
          return conn.loader;
        },
        sleep: (ms) => (ms === 1000 ? new Promise(() => {}) : Promise.resolve()),
        devices: {
          knownFastboot: async () => undefined,
          requestFastboot: openInstaller,
          knownAdb: async () => undefined,
          requestAdb: async () => ({ run: async () => ({ out: '1', code: 0 }), push: async () => {} }),
        },
      }, initial(flowKind));
      session.asks.open = (_, action) => action();
      return { session, getFelCalls: () => requestFelCalls };
    };

    const startUndoToConnect = async (s: Session) => {
      await s.openUndo();
      check(s.store.state.undo.ready, 'Undo did not load backup');
      s.store.dispatch({ type: 'undo', patch: { depth: 'keep', appsBack: true } });
      await s.undoContinue();
      check(s.store.state.screen === 'connect', `expected connect, got ${s.store.state.screen}`);
    };

    return { disk, storageMap, makeSession, startUndoToConnect, restore };
  }

  // 1. Cut -> reload -> stop -> Continue on open link -> Done
  {
    const env = await setupEnv();
    try {
      const { session: s1 } = env.makeSession({ storage: env.storageMap, cutFirstBootWrite: true });
      await env.startUndoToConnect(s1);
      await s1.connectFel();
      check(s1.store.state.screen === 'error', 'expected cut to land on error');
      check(!equal(env.disk.parts.get(copy)!, stockCopy), 'temporary loader must remain after cut');
      s1.close();

      // Reload with fingerprint: stops on interrupted, keeps temporary loader open, Continue runs on open link!
      const { session: s2, getFelCalls } = env.makeSession({ storage: env.storageMap });
      await env.startUndoToConnect(s2);
      await s2.connectFel();
      check(s2.store.state.screen === 'error', 'expected interrupted stop');
      check(s2.store.state.failure?.bootCheckStop?.interrupted === true, 'expected proven interrupted');
      check(s2.store.state.failure?.bootCheckStop?.loaderKept === true, 'expected loaderKept');
      check(!equal(env.disk.parts.get(copy)!, stockCopy), 'Copy A must stay temporary loader on stop');
      check(s2.store.state.log.some((l) => l.includes(LOADER_KEPT)), 'expected LOADER_KEPT log');
      check(!s2.store.state.log.some((l) => l.includes(LOADER_PUT_BACK)), 'must not log LOADER_PUT_BACK');

      const beforeContinue = getFelCalls();
      await s2.undoRestoreAnyway();
      check(getFelCalls() === beforeContinue, 'Continue must reuse open link without new Loader entry');
      check(s2.store.get().screen === 'done', `expected done after Continue, got ${s2.store.get().screen}`);
      check(equal(env.disk.parts.get('boot')!, boots.stock), 'boot not restored to stock');
      check(equal(env.disk.parts.get(copy)!, stockCopy), 'Copy A not restored to stock');
      check(env.disk.mode === 'android', 'panel did not restart into Android');
      check(env.storageMap.size === 0, 'interrupted record not cleared');
      s2.close();
    } finally { env.restore(); }
  }

  // 2. Cut -> other browser (no fingerprint) -> stop keeping temporary loader -> two-step override on open link -> Done
  {
    const env = await setupEnv();
    try {
      const { session: s1 } = env.makeSession({ storage: env.storageMap, cutFirstBootWrite: true });
      await env.startUndoToConnect(s1);
      await s1.connectFel();
      s1.close();

      // Empty storage map simulates another browser / computer with no fingerprint
      const { session: s2, getFelCalls } = env.makeSession({ storage: new Map() });
      await env.startUndoToConnect(s2);
      await s2.connectFel();
      check(s2.store.state.screen === 'error', 'expected stop without fingerprint');
      check(!s2.store.state.failure?.bootCheckStop?.interrupted, 'must not claim proven interrupted without fingerprint');
      check(s2.store.state.failure?.bootCheckStop?.loaderKept === true, 'must keep loader when panel arrived with temporary loader / corrupt boot');
      check(!equal(env.disk.parts.get(copy)!, stockCopy), 'Copy A must stay temporary loader');

      const beforeOverride = getFelCalls();
      await s2.undoRestoreAnyway();
      check(getFelCalls() === beforeOverride, 'override must reuse open link');
      check(s2.store.get().screen === 'done', `expected done after override, got ${s2.store.get().screen}`);
      check(equal(env.disk.parts.get('boot')!, boots.stock), 'boot not restored to stock');
      check(equal(env.disk.parts.get(copy)!, stockCopy), 'Copy A not restored to stock');
      s2.close();
    } finally { env.restore(); }
  }

  // 3. Cut -> reload -> stop -> close tab while asking -> nothing written, temporary loader stays -> new visit finishes
  {
    const env = await setupEnv();
    try {
      const { session: s1 } = env.makeSession({ storage: env.storageMap, cutFirstBootWrite: true });
      await env.startUndoToConnect(s1);
      await s1.connectFel();
      s1.close();

      const { session: s2 } = env.makeSession({ storage: env.storageMap });
      await env.startUndoToConnect(s2);
      await s2.connectFel();
      check(s2.store.state.screen === 'error', 'expected interrupted stop');
      check(s2.store.state.failure?.bootCheckStop?.loaderKept === true, 'expected loaderKept');
      const bootSnapshot = env.disk.parts.get('boot')!.slice();
      s2.close(); // close tab while asking!
      check(equal(env.disk.parts.get('boot')!, bootSnapshot), 'closing while asking must not write boot');
      check(!equal(env.disk.parts.get(copy)!, stockCopy), 'closing while asking must keep temporary loader');

      // New visit gets back into Loader without cold entry and completes restore
      const { session: s3 } = env.makeSession({ storage: env.storageMap });
      await env.startUndoToConnect(s3);
      await s3.connectFel();
      check(s3.store.state.screen === 'error', 'expected interrupted stop on revisit');
      await s3.undoRestoreAnyway();
      check(s3.store.get().screen === 'done', `expected done on revisit, got ${s3.store.get().screen}`);
      check(equal(env.disk.parts.get('boot')!, boots.stock), 'boot not restored to stock');
      check(equal(env.disk.parts.get(copy)!, stockCopy), 'Copy A not restored to stock');
      s3.close();
    } finally { env.restore(); }
  }

  // 4. Another healthy panel (stock Copy A + valid different firmware boot) restores stock Copy A and reboots normally
  {
    const healthyOther = clone(fixture.stock);
    healthyOther.set('boot', boots.other.slice());
    const env = await setupEnv(healthyOther);
    try {
      const { session: s } = env.makeSession({ storage: new Map() });
      await env.startUndoToConnect(s);
      await s.connectFel();
      check(s.store.state.screen === 'error', 'expected mismatch stop on healthy other panel');
      check(s.store.state.failure?.bootCheckStop?.kind === 'mismatch', 'expected mismatch');
      check(!s.store.state.failure?.bootCheckStop?.loaderKept, 'healthy mismatch must not keep temporary loader');
      check(s.store.state.log.some((l) => l.includes(LOADER_PUT_BACK)), 'healthy mismatch must log LOADER_PUT_BACK');
      check(!s.store.state.log.some((l) => l.includes(LOADER_KEPT)), 'healthy mismatch must not log LOADER_KEPT');
      check(equal(env.disk.parts.get(copy)!, stockCopy), 'healthy mismatch must restore stock Copy A');
      check(equal(env.disk.parts.get('boot')!, boots.other), 'healthy mismatch must not write boot');
      check(env.disk.mode === 'android', 'healthy mismatch must restart into Android');
      s.close();
    } finally { env.restore(); }
  }

  // 5. Point 1 (blocker): Cut Undo during boot -> next visit chooses Install -> Install stops early
  //    (bootInspect / backupSave / appDownload) -> MUST keep temporary loader so panel stays reachable!
  for (const failInstall of ['bootInspect', 'backupSave', 'appDownload'] as const) {
    const env = await setupEnv();
    try {
      const { session: sCut } = env.makeSession({ storage: env.storageMap, cutFirstBootWrite: true });
      await env.startUndoToConnect(sCut);
      await sCut.connectFel();
      check(sCut.store.state.screen === 'error', 'expected cut to error');
      sCut.close();

      const { session: sInstall } = env.makeSession({ storage: new Map(), flow: 'install', failInstall });
      await sInstall.connectFel();
      check(sInstall.store.state.screen === 'error', `expected Install stop on ${failInstall}`);
      check(sInstall.store.state.failure?.diagnosis?.loader === 'kept', `${failInstall}: expected InstallStop loader=kept`);
      check(sInstall.store.state.failure?.loaderKept === true, `${failInstall}: expected failure.loaderKept`);
      check(sInstall.store.state.failure?.happened?.includes('still in recovery mode'), `${failInstall}: expected recovery notice`);
      check(sInstall.store.state.failure?.fix?.includes('Reconnect'), `${failInstall}: expected reconnect fix`);
      check(sInstall.store.state.log.some((l) => l.includes(LOADER_KEPT)), `${failInstall}: expected LOADER_KEPT`);
      check(!sInstall.store.state.log.some((l) => l.includes(LOADER_PUT_BACK)), `${failInstall}: must not restore stock loader`);
      check(!equal(env.disk.parts.get(copy)!, stockCopy), `${failInstall}: Copy A must stay temporary loader`);
      sInstall.close();

      // Panel is STILL reachable without cold entry! Undo recovers cleanly.
      const { session: sUndo } = env.makeSession({ storage: env.storageMap });
      await env.startUndoToConnect(sUndo);
      await sUndo.connectFel();
      check(sUndo.store.state.screen === 'error', `${failInstall}: expected interrupted stop on recovery`);
      await sUndo.undoRestoreAnyway();
      check(sUndo.store.get().screen === 'done', `${failInstall}: expected recovery undo to finish`);
      check(equal(env.disk.parts.get('boot')!, boots.stock), `${failInstall}: boot restored`);
      check(equal(env.disk.parts.get(copy)!, stockCopy), `${failInstall}: Copy A restored`);
      sUndo.close();
    } finally { env.restore(); }
  }

  // 6. Point 2 (Undo reverse): panel arrived with temporary loader + WHOLE boot + wrong backup -> restores stock Copy A & reboots!
  {
    const env = await setupEnv();
    try {
      // First get the real temporary loader bytes into Copy A by running a cut, then put WHOLE boots.other in boot
      const { session: sCut } = env.makeSession({ storage: env.storageMap, cutFirstBootWrite: true });
      await env.startUndoToConnect(sCut);
      await sCut.connectFel();
      sCut.close();
      const tempCopy = env.disk.parts.get(copy)!.slice();
      check(!equal(tempCopy, stockCopy), 'expected temporary loader in Copy A');

      // Case 6a: whole boot + boot mismatch -> restores stock Copy A and reboots into Android
      env.disk.parts.get('boot')!.set(boots.other);
      const { session: sWhole } = env.makeSession({ storage: new Map() });
      await env.startUndoToConnect(sWhole);
      await sWhole.connectFel();
      check(sWhole.store.state.screen === 'error', 'expected mismatch stop');
      check(!sWhole.store.state.failure?.loaderKept, 'whole boot must not keep temporary loader');
      check(sWhole.store.state.log.some((l) => l.includes(LOADER_PUT_BACK)), 'whole boot must log LOADER_PUT_BACK');
      check(!sWhole.store.state.log.some((l) => l.includes(LOADER_KEPT)), 'whole boot must not log LOADER_KEPT');
      check(equal(env.disk.parts.get(copy)!, stockCopy), 'whole boot must restore stock Copy A');
      check(env.disk.mode === 'android', 'whole boot must reboot into Android');
      sWhole.close();

      // Case 6b: whole boot + BackupRefused (wrong uboot_a) -> restores stock Copy A and reboots into Android
      env.disk.parts.get(copy)!.set(tempCopy);
      env.disk.parts.get('boot')!.set(boots.other);
      const { session: sRefused } = env.makeSession({ storage: new Map() });
      const sPriv = sRefused as unknown as { confirmedUndo?: { id?: string; files: Map<string, Uint8Array> } };
      sPriv.confirmedUndo = {
        id: 'wrong-loader-backup',
        files: new Map([['boot', boots.stock.slice()], [copy, new Uint8Array(stockCopy.length).fill(0x55)]]),
      };
      sRefused.store.dispatch({ type: 'undo', patch: { depth: 'keep', appsBack: true, tried: true, ready: true } });
      sRefused.store.dispatch({ type: 'go', screen: 'connect', flow: 'undo' });
      await sRefused.connectFel();
      check(sRefused.store.state.screen === 'error', 'expected BackupRefused stop');
      check(!sRefused.store.state.failure?.loaderKept, 'whole boot + BackupRefused must not keep temporary loader');
      check(sRefused.store.state.log.some((l) => l.includes(LOADER_PUT_BACK)), 'whole boot + BackupRefused must log LOADER_PUT_BACK');
      check(equal(env.disk.parts.get(copy)!, stockCopy), 'whole boot + BackupRefused must restore stock Copy A');
      check(env.disk.mode === 'android', 'whole boot + BackupRefused must reboot into Android');
      sRefused.close();
    } finally { env.restore(); }
  }

  // 7. Disconnect during the very first chunk of boot BEFORE flashVerified calls onProgress:
  //    onWriteStart must already have set touched=true and bootWriteStarted=true so failure says "may have started",
  //    appsBack stays true, temporary loader stays, and a reload recovers cleanly without cold entry.
  {
    const env = await setupEnv();
    try {
      const { session: sCut } = env.makeSession({ storage: env.storageMap, cutFirstBootWrite: 'before-progress' });
      await env.startUndoToConnect(sCut);
      await sCut.connectFel();
      check(sCut.store.state.screen === 'error', 'before-progress cut must reach error');
      check(sCut.store.state.touched === true, 'before-progress cut must mark touched=true');
      check(sCut.store.state.undo.bootWriteStarted === true, 'before-progress cut must set bootWriteStarted=true');
      check(sCut.store.state.undo.appsBack === true, 'before-progress cut must keep appsBack=true');
      check(sCut.store.state.failure?.wrote === true, 'before-progress cut must set failure.wrote=true');
      check(
        Boolean(
          sCut.store.state.failure?.happened
          && /(was written|may have started)/i.test(sCut.store.state.failure.happened)
          && !/nothing was written|wrote nothing/i.test(sCut.store.state.failure.happened),
        ),
        `before-progress cut must report written/may-have-started, got: ${sCut.store.state.failure?.happened}`,
      );
      check(!equal(env.disk.parts.get(copy)!, stockCopy), 'before-progress cut must leave temporary loader in Copy A');
      sCut.close();

      const { session: sRecover } = env.makeSession({ storage: env.storageMap });
      await env.startUndoToConnect(sRecover);
      await sRecover.connectFel();
      check(sRecover.store.state.screen === 'error', 'revisit after before-progress cut must stop on interrupted boot');
      check(sRecover.store.state.failure?.bootCheckStop?.interrupted === true, 'revisit must prove interrupted');
      await sRecover.undoRestoreAnyway();
      check(sRecover.store.get().screen === 'done', 'Continue after before-progress cut must finish');
      check(equal(env.disk.parts.get('boot')!, boots.stock), 'boot restored to stock');
      check(equal(env.disk.parts.get(copy)!, stockCopy), 'Copy A restored to stock');
      sRecover.close();
    } finally { env.restore(); }
  }
  void BackupRefused;
}
