import type { AdbKey } from '@glassworks/adb';
import { bootImage, pattern } from '@glassworks/bootpatch/synth';
import { LOADER_KEPT, LOADER_PUT_BACK, type KilnFrame } from '@glassworks/kiln-core';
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

/** Compute AOSP mkbootimg SHA-1 boot id over the header-version blocks and stamp it at offset 576. */
async function stampSha1BootId(img: Uint8Array, version: 0 | 2, blocks: Uint8Array[]): Promise<Uint8Array> {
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
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-1', all));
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
    version, pageSize: 2048, size: BOOT_BYTES, id: 'sha1',
    kernel, ramdisk: stockRamdisk, second, ...(version === 2 ? { dtb } : {}),
  });
  const patchedRaw = bootImage({
    version, pageSize: 2048, size: BOOT_BYTES, id: 'sha1',
    kernel, ramdisk: patchedRamdisk, second, ...(version === 2 ? { dtb } : {}),
  });
  const otherRaw = bootImage({
    version, pageSize: 2048, size: BOOT_BYTES, id: 'sha1',
    kernel: otherKernel, ramdisk: stockRamdisk, second, ...(version === 2 ? { dtb } : {}),
  });
  return {
    stock: await stampSha1BootId(stockRaw, version, [kernel, stockRamdisk, second, empty, dtb]),
    patched: await stampSha1BootId(patchedRaw, version, [kernel, patchedRamdisk, second, empty, dtb]),
    other: await stampSha1BootId(otherRaw, version, [otherKernel, stockRamdisk, second, empty, dtb]),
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
    const makeSession = (opts: { storage: Map<string, string>; cutFirstBootWrite?: boolean }) => {
      const rec = new Recorder();
      const panel = new Panel(fixture, frame, disk, rec, 'keep');
      let dropNextBoot = Boolean(opts.cutFirstBootWrite);
      let conn: ReturnType<typeof fixture.connect> | undefined;
      const openInstaller = async () => {
        const link = await (conn ?? fixture.connect(panel)).installer();
        const origFlash = link.flashVerified.bind(link);
        link.flashVerified = async (part, data, onProgress) => {
          if (dropNextBoot && part === 'boot') {
            dropNextBoot = false;
            onProgress?.('write', 4 * BLK - 1024, data.length);
            disk.parts.get('boot')!.set(halfBoot);
            throw new DOMException('The device was disconnected', 'NetworkError');
          }
          return origFlash(part, data, onProgress);
        };
        return link;
      };
      const session = new Session({
        frame,
        recipe: fixture.recipe(),
        backups: panel.backups,
        interruptedStorage: makeStorage(opts.storage),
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
      }, initial('undo'));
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
}
