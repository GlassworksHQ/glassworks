// Real-engine Part 2 test (node environment, real Gen 2 RockUSB loader + put-back):
// After giveBack sets inRecovery: true, a recovery boot mismatch puts the stock loader back
// (LOADER_PUT_BACK) and clears inRecovery to false so the panel is back in Android and Connect doesn't
// falsely claim it's restarting into recovery on its own.
import { afterEach, describe, expect, it } from 'vitest';
import { patchBootImage, withVbmetaFlags, type MagiskBinaries, type PatchInput } from '@glassworks/bootpatch';
import { S_IFDIR, S_IFREG, bootImage, cpioNewc, elf, gzipStored, pattern } from '@glassworks/bootpatch/synth';
import { s1Plus } from '@glassworks/aqara-s1-plus-installer';
import { bootResource, otherBootlogo } from '../../../../frames/aqara-s1-plus/installer/test/fakes';
import {
  BackupStore, LOADER_KEPT, LOADER_PUT_BACK, RockUsbInstaller, RockUsbLoader, backupFile, type BackupMeta,
} from '@glassworks/kiln-core';
import { RockUsbDevice } from '@glassworks/rockusb';
import { SIM_LAYOUT as DAHUA_SIM, vthRecipe } from '@glassworks/dahua-vth5341g-installer';
import { fakeVth } from '@glassworks/dahua-vth5341g-installer/fakes';
import { SIM_LAYOUT as X1I_SIM, x1iRecipe } from '@glassworks/shelly-wall-display-x1i-installer';
import { fakeX1i } from '@glassworks/shelly-wall-display-x1i-installer/fakes';
import { SIM_LAYOUT as X2I_SIM, temporaryLoader as x2iTemporaryLoader, x2iRecipe } from '@glassworks/shelly-wall-display-x2i-installer';
import { fakeX2i } from '@glassworks/shelly-wall-display-x2i-installer/fakes';
import { kilnFrame as x2iFrame } from '@glassworks/shelly-wall-display-x2i-installer/kiln';
import { SIM_LAYOUT as XL_SIM, temporaryLoader as xlTemporaryLoader, xlRecipe } from '@glassworks/shelly-wall-display-xl-installer';
import { fakeXl } from '@glassworks/shelly-wall-display-xl-installer/fakes';
import { kilnFrame as xlFrame } from '@glassworks/shelly-wall-display-xl-installer/kiln';
import { SIM_LAYOUT as NSPANEL_SIM, nspanelRecipe } from '@glassworks/sonoff-nspanel-pro-120-installer';
import { fakeNspanel } from '@glassworks/sonoff-nspanel-pro-120-installer/fakes';
import { SIM_LAYOUT, gen2Recipe, temporaryLoader } from '@glassworks/sonoff-nspanel-pro-gen2-installer';
import { ARM64_BUSYBOX, ROOT_FILES, fakeGen2 } from '@glassworks/sonoff-nspanel-pro-gen2-installer/fakes';
import { kilnFrame as gen2Frame } from '@glassworks/sonoff-nspanel-pro-gen2-installer/kiln';
import { installFakeIdb } from '../../../packages/kiln-core/test/fakeIdb';
import { demoBootImage } from '../src/wizard/demo';
import { frame as s1PlusUi } from './s1-frame';
import { failureLog, registry } from '../src/wizard/registry';
import { Session } from '../src/wizard/session';
import { englishKilnT, failureAdvice } from '../src/wizard/truth';

let restoreIdb: (() => void) | undefined;
afterEach(() => {
  restoreIdb?.();
  restoreIdb = undefined;
});

const EM_AARCH64 = 183;
const FAKE_MAGISK: MagiskBinaries = {
  magiskinit: elf(EM_AARCH64, pattern(700, 10)),
  magisk: elf(EM_AARCH64, pattern(900, 11)),
  initLd: elf(EM_AARCH64, pattern(300, 12)),
};
const realPatch = (input: PatchInput) =>
  patchBootImage({
    boot: input.boot,
    headerVersion: input.headerVersion,
    magisk: FAKE_MAGISK,
    overlay: input.overlay,
    preinitDevice: input.preinitDevice,
  });

const GEN2_ASSETS: Record<string, Uint8Array> = {
  magisk: new Uint8Array(16),
  'gen2-rc': ROOT_FILES.rc,
  'gen2-frame-sh': ROOT_FILES.frameSh,
  'loader-sh': ROOT_FILES.loaderSh,
  'agent-lib-sh': ROOT_FILES.agentLibSh,
  'gen2-agent-sh': ROOT_FILES.agentSh,
  'ns-radio-sh': ROOT_FILES.radioSh,
  'ns-serial-bridge': ROOT_FILES.serialBridge,
  'ns-modes-sh': ROOT_FILES.modesSh,
  'ns-radio-tool': ROOT_FILES.radioTool,
  'ns-otbr-agent': ROOT_FILES.otbrAgent,
  'ns-ot-ctl': ROOT_FILES.otCtl,
  'gen2-ncp': ROOT_FILES.ncp,
  'gen2-rcp': ROOT_FILES.rcp,
  'gen2-router': ROOT_FILES.router,
  'update-sh': ROOT_FILES.updateSh,
  'firstboot-sh': ROOT_FILES.firstbootSh,
  'xl-verify': ROOT_FILES.verify,
  'bundle-keys': ROOT_FILES.bundleKeys,
};

describe('real Gen 2 recipe with loader write and put-back', () => {
  it('clears both inRecovery and appsBack when LOADER_PUT_BACK runs after a boot mismatch, while keeping appOutcome for truthful copy', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('gen2-point22-db');
    const panel = await fakeGen2({ layout: SIM_LAYOUT });
    const stockBoot = new Uint8Array(panel.part('boot'));
    const stockUbootA = new Uint8Array(panel.copyA());

    // Build a stock backup with a DIFFERENT kernel byte so Copy B passes but compareBoot stops!
    const otherKernelBoot = new Uint8Array(stockBoot);
    otherKernelBoot[2048 + 64] = (otherKernelBoot.at(2048 + 64) ?? 0) ^ 0xff;
    const files = await Promise.all([
      backupFile('boot', otherKernelBoot),
      backupFile('uboot_a', stockUbootA),
    ]);
    const meta: BackupMeta = {
      id: 'sonoff-gen2-backup-20261220-164500',
      created: '2026-12-20T16:45:00Z',
      bootWasPatched: false,
      files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
    };
    await store.save(meta, files);

    // Put a real patched boot on the panel (matching stockBoot's kernel, differing from otherKernelBoot)
    const recipe = gen2Recipe({ layout: SIM_LAYOUT, busybox: async () => ARM64_BUSYBOX, patch: realPatch });
    const patchedBoot = await recipe.patchBoot({
      backup: new Map([['boot', stockBoot]]),
      asset: async (n) => GEN2_ASSETS[n] ?? new Uint8Array(16),
      hasAsset: async (n) => n in GEN2_ASSETS,
      adbPublicKey: 'QAAAA test@example',
      branding: false,
      log: () => {},
    });
    const bootPart = SIM_LAYOUT.parts.boot;
    if (!bootPart) throw new Error('missing boot part');
    await new RockUsbDevice(panel.device).writeLba(bootPart.startLba, patchedBoot);

    const frame = {
      ...gen2Frame,
      recipe,
      giveBack: async () => ({ app: 'removed' as const, note: 'Glassworks is removed.', inRecovery: true }),
    };
    const session = new Session({
      recipe,
      frame,
      requestFel: async () => new RockUsbLoader(panel.device),
      asset: async (n) => GEN2_ASSETS[n] ?? new Uint8Array(16),
      hasAsset: async (n) => n in GEN2_ASSETS,
      backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      sleep: async () => {},
      devices: {
        knownFastboot: async () => (panel.device.unlocked ? RockUsbInstaller.open(panel.device, SIM_LAYOUT, temporaryLoader) : undefined),
        requestFastboot: async () => RockUsbInstaller.open(panel.device, SIM_LAYOUT, temporaryLoader),
        knownAdb: async () => undefined,
        requestAdb: async () => ({ run: async () => ({ out: '', code: 0 }), push: async () => {} }),
      },
    });

    await session.openUndo();
    await new Promise((r) => setTimeout(r));
    await session.undoContinue();
    await session.undoRemove();
    // giveBack rebooted the panel into Loader: inRecovery is true
    expect(session.store.state.undo).toMatchObject({ appsBack: true, inRecovery: true });
    expect(session.store.state.screen).toBe('connect');

    // Connect -> Copy B passes, compareBoot stops with mismatch, restoreLoader puts stock loader back and reboots into Android!
    await session.connectFel();
    expect(session.store.state.screen).toBe('error');
    expect(session.store.state.failure?.bootCheckStop?.kind).toBe('mismatch');
    expect(session.store.state.log.some((l) => l.includes(LOADER_PUT_BACK))).toBe(true);
    expect(Buffer.from(panel.copyA()).equals(stockUbootA)).toBe(true);
    expect(Buffer.from(panel.part('boot')).equals(patchedBoot)).toBe(true);
    // LOADER_PUT_BACK restarted the panel into Android -> clears both inRecovery and appsBack so the next try runs unprovision again!
    expect(session.store.state.undo.inRecovery).toBe(false);
    expect(session.store.state.undo.appsBack).toBe(false);
    expect(session.store.state.undo.appOutcome).toBe('removed');
    session.close();
  });

  it.each([
    ['first', 0],
    ['middle', 3],
    ['last', 7],
  ] as const)('interrupted restore at %s block survives reload -> Continue -> Done clears record and restores stock boot + loader', async (_where, blockIdx) => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore(`gen2-interrupted-${blockIdx}-db`);
    const panel = await fakeGen2({ layout: SIM_LAYOUT });
    const stockUbootA = new Uint8Array(panel.copyA());
    const enc = new TextEncoder();
    const BLK = 65_536;
    const bootSize = 8 * BLK; // matches SIM_LAYOUT.parts.boot (1024 sectors = 512 KiB = 8 blocks)
    const kernel = pattern(300_000, 81);
    kernel.set(enc.encode('ARM\x64'), 0x38);
    const stockBoot = bootImage({
      version: 2,
      pageSize: 2048,
      kernel,
      second: pattern(90_000, 82),
      dtb: pattern(70_000, 83),
      id: 'sha1',
      size: bootSize,
      ramdisk: gzipStored(cpioNewc([
        { name: 'init', mode: S_IFREG | 0o750, data: elf(EM_AARCH64, pattern(5000, 84)) },
        { name: 'system', mode: S_IFDIR | 0o755 },
        { name: 'init.rc', mode: S_IFREG | 0o750, data: 'on init\n' },
      ])),
    });
    const files = await Promise.all([
      backupFile('boot', stockBoot),
      backupFile('uboot_a', stockUbootA),
    ]);
    const meta: BackupMeta = {
      id: 'sonoff-gen2-backup-20261220-164500',
      created: '2026-12-20T16:45:00Z',
      bootWasPatched: false,
      files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
    };
    await store.save(meta, files);

    const recipe = gen2Recipe({ layout: SIM_LAYOUT, busybox: async () => ARM64_BUSYBOX, patch: realPatch });
    const patchedBoot = await recipe.patchBoot({
      backup: new Map([['boot', stockBoot]]),
      asset: async (n) => GEN2_ASSETS[n] ?? new Uint8Array(16),
      hasAsset: async (n) => n in GEN2_ASSETS,
      adbPublicKey: 'QAAAA test@example',
      branding: false,
      log: () => {},
    });
    const bootPart = SIM_LAYOUT.parts.boot;
    if (!bootPart) throw new Error('missing boot part');
    await new RockUsbDevice(panel.device).writeLba(bootPart.startLba, patchedBoot);

    const halfBoot = patchedBoot.slice();
    halfBoot.set(stockBoot.subarray(0, blockIdx * BLK), 0);
    halfBoot.fill(0xee, blockIdx * BLK, (blockIdx + 1) * BLK);

    // Shared in-memory Storage simulating window.localStorage across a reload in Node
    const storageMap = new Map<string, string>();
    const sharedStorage: Pick<Storage, 'getItem' | 'setItem' | 'removeItem'> = {
      getItem: (k) => storageMap.get(k) ?? null,
      setItem: (k, v) => { storageMap.set(k, v); },
      removeItem: (k) => { storageMap.delete(k); },
    };

    let dropFirstWrite = true;
    const openLink = async () => {
      const link = await RockUsbInstaller.open(panel.device, SIM_LAYOUT, temporaryLoader);
      const origFlash = link.flashVerified.bind(link);
      link.flashVerified = async (part, data, onProgress) => {
        if (dropFirstWrite && part === 'boot') {
          dropFirstWrite = false;
          onProgress?.('write', (blockIdx + 1) * BLK - 1024, data.length);
          await new RockUsbDevice(panel.device).writeLba(bootPart.startLba, halfBoot);
          throw new Error('transfer error: the device was disconnected');
        }
        return origFlash(part, data, onProgress);
      };
      return link;
    };

    const frame = {
      ...gen2Frame,
      recipe,
      giveBack: async () => ({ app: 'removed' as const, note: 'Glassworks is removed.', inRecovery: true }),
    };
    let requestFelCalls = 0;
    const panelCanEnterLoader = () => {
      requestFelCalls++;
      const bootNow = panel.part('boot');
      const bootHealthy = Buffer.from(bootNow).equals(stockBoot) || Buffer.from(bootNow).equals(patchedBoot);
      const hasStockLoader = Buffer.from(panel.copyA()).equals(stockUbootA);
      // Real panel without a hardware resistor/bridge: once Copy A is stock and boot is half-written,
      // Android cannot start and autoLoader is gone, so Loader cannot be entered!
      if (hasStockLoader && !bootHealthy) {
        throw new Error('panel cannot enter Loader without a hardware bridge: Copy A is stock and boot is broken');
      }
      return new RockUsbLoader(panel.device);
    };
    const makeSession = () => new Session({
      recipe,
      frame,
      interruptedStorage: sharedStorage,
      requestFel: async () => panelCanEnterLoader(),
      asset: async (n) => GEN2_ASSETS[n] ?? new Uint8Array(16),
      hasAsset: async (n) => n in GEN2_ASSETS,
      backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      sleep: async () => {},
      devices: {
        knownFastboot: async () => (panel.device.unlocked ? openLink() : undefined),
        requestFastboot: async () => openLink(),
        knownAdb: async () => undefined,
        requestAdb: async () => ({ run: async () => ({ out: '', code: 0 }), push: async () => {} }),
      },
    });

    // Session 1: starts restore and drops mid-boot write; record saved in sharedStorage
    const s1 = makeSession();
    await s1.openUndo();
    await new Promise((r) => setTimeout(r));
    await s1.undoContinue();
    await s1.undoRemove();
    await s1.connectFel();
    expect(s1.store.state.screen).toBe('error');
    const storageKey = `kiln.interruptedRestore.${gen2Frame.id}`;
    expect(storageMap.has(storageKey)).toBe(true);
    s1.close();

    // Session 2 (reload): picks same backup, connects -> proves interrupted and KEEPS temporary loader open!
    const s2 = makeSession();
    await s2.openUndo();
    await new Promise((r) => setTimeout(r));
    await s2.undoContinue();
    await s2.undoSkipRemove();
    await s2.connectFel();
    expect(s2.store.state.screen).toBe('error');
    expect(s2.store.state.failure?.bootCheckStop?.interrupted).toBe(true);
    expect(s2.store.state.failure?.bootCheckStop?.kind).toBe(blockIdx === 0 ? 'unreadable' : 'mismatch');
    expect(s2.store.state.failure?.bootCheckStop?.loaderKept).toBe(true);
    expect(s2.store.state.failure?.loaderKept).toBe(true);
    expect(s2.store.state.failure?.title).toBe('Your restore stopped partway');
    expect(s2.store.state.failure?.happened).toContain('screen stays dark until the restore is finished');
    expect(s2.store.state.log.some((l) => l.includes(LOADER_KEPT))).toBe(true);
    expect(s2.store.state.log.some((l) => l.includes(LOADER_PUT_BACK))).toBe(false);
    expect(Buffer.from(panel.copyA()).equals(stockUbootA)).toBe(false);

    // Continue runs directly on the open Loader link (no reboot, no new Loader entry) -> Done, stock boot & Copy A restored
    const felBeforeContinue = requestFelCalls;
    await s2.undoRestoreAnyway();
    expect(requestFelCalls).toBe(felBeforeContinue);
    expect(s2.store.state.screen).toBe('done');
    expect(Buffer.from(panel.part('boot')).equals(stockBoot)).toBe(true);
    expect(Buffer.from(panel.copyA()).equals(stockUbootA)).toBe(true);
    expect(storageMap.has(storageKey)).toBe(false);
    s2.close();
  });

  it('cut -> other browser (no fingerprint), close while asking, choose another backup on open link, and another healthy panel', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('gen2-cut-recovery-edge-db');
    const panel = await fakeGen2({ layout: SIM_LAYOUT });
    const stockUbootA = new Uint8Array(panel.copyA());
    const enc = new TextEncoder();
    const BLK = 65_536;
    const bootSize = 8 * BLK;
    const makeRealBoot = (seed: number) => {
      const kernel = pattern(300_000, seed);
      kernel.set(enc.encode('ARM\x64'), 0x38);
      return bootImage({
        version: 2,
        pageSize: 2048,
        kernel,
        second: pattern(90_000, seed + 1),
        dtb: pattern(70_000, seed + 2),
        id: 'sha1',
        size: bootSize,
        ramdisk: gzipStored(cpioNewc([
          { name: 'init', mode: S_IFREG | 0o750, data: elf(EM_AARCH64, pattern(5000, seed + 3)) },
          { name: 'system', mode: S_IFDIR | 0o755 },
          { name: 'init.rc', mode: S_IFREG | 0o750, data: 'on init\n' },
        ])),
      });
    };
    const stockBoot = makeRealBoot(91);
    const otherBoot = makeRealBoot(95); // different firmware (different kernel/dtb)

    const rightFiles = await Promise.all([backupFile('boot', stockBoot), backupFile('uboot_a', stockUbootA)]);
    const rightMeta: BackupMeta = {
      id: 'sonoff-gen2-backup-20261220-164500',
      created: '2026-12-20T16:45:00Z',
      bootWasPatched: false,
      files: rightFiles.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
    };
    const wrongFiles = await Promise.all([backupFile('boot', otherBoot), backupFile('uboot_a', stockUbootA)]);
    const wrongMeta: BackupMeta = {
      id: 'sonoff-gen2-backup-20261221-164500',
      created: '2026-12-21T16:45:00Z',
      bootWasPatched: false,
      files: wrongFiles.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
    };
    await store.save(rightMeta, rightFiles);
    await store.save(wrongMeta, wrongFiles);

    const recipe = gen2Recipe({ layout: SIM_LAYOUT, busybox: async () => ARM64_BUSYBOX, patch: realPatch });
    const patchedBoot = await recipe.patchBoot({
      backup: new Map([['boot', stockBoot]]),
      asset: async (n) => GEN2_ASSETS[n] ?? new Uint8Array(16),
      hasAsset: async (n) => n in GEN2_ASSETS,
      adbPublicKey: 'QAAAA test@example',
      branding: false,
      log: () => {},
    });
    const bootPart = SIM_LAYOUT.parts.boot;
    if (!bootPart) throw new Error('missing boot part');
    await new RockUsbDevice(panel.device).writeLba(bootPart.startLba, patchedBoot);

    const halfBoot = patchedBoot.slice();
    halfBoot.set(stockBoot.subarray(0, 3 * BLK), 0);
    halfBoot.fill(0xee, 3 * BLK, 4 * BLK);

    // No shared localStorage (empty map per session -> simulates another browser/computer with no fingerprint)
    const emptyStorage: Pick<Storage, 'getItem' | 'setItem' | 'removeItem'> = {
      getItem: () => null,
      setItem: () => {},
      removeItem: () => {},
    };

    let dropFirstWrite = true;
    const openLink = async () => {
      const link = await RockUsbInstaller.open(panel.device, SIM_LAYOUT, temporaryLoader);
      const origFlash = link.flashVerified.bind(link);
      link.flashVerified = async (part, data, onProgress) => {
        if (dropFirstWrite && part === 'boot') {
          dropFirstWrite = false;
          onProgress?.('write', 4 * BLK - 1024, data.length);
          await new RockUsbDevice(panel.device).writeLba(bootPart.startLba, halfBoot);
          throw new Error('transfer error: the device was disconnected');
        }
        return origFlash(part, data, onProgress);
      };
      return link;
    };

    const frame = {
      ...gen2Frame,
      recipe,
      giveBack: async () => ({ app: 'removed' as const, note: 'Glassworks is removed.', inRecovery: true }),
    };
    let requestFelCalls = 0;
    const panelCanEnterLoader = () => {
      requestFelCalls++;
      const bootNow = panel.part('boot');
      const bootHealthy = Buffer.from(bootNow).equals(stockBoot) || Buffer.from(bootNow).equals(patchedBoot);
      const hasStockLoader = Buffer.from(panel.copyA()).equals(stockUbootA);
      if (hasStockLoader && !bootHealthy) {
        throw new Error('panel cannot enter Loader without a hardware bridge: Copy A is stock and boot is broken');
      }
      return new RockUsbLoader(panel.device);
    };
    const makeSession = () => new Session({
      recipe,
      frame,
      interruptedStorage: emptyStorage,
      requestFel: async () => panelCanEnterLoader(),
      asset: async (n) => GEN2_ASSETS[n] ?? new Uint8Array(16),
      hasAsset: async (n) => n in GEN2_ASSETS,
      backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      sleep: async () => {},
      devices: {
        knownFastboot: async () => (panel.device.unlocked ? openLink() : undefined),
        requestFastboot: async () => openLink(),
        knownAdb: async () => undefined,
        requestAdb: async () => ({ run: async () => ({ out: '', code: 0 }), push: async () => {} }),
      },
    });

    // 1. Cut during boot write (leaving temporary loader in Copy A and half-written boot)
    const s1 = makeSession();
    await s1.openUndo();
    await new Promise((r) => setTimeout(r));
    await s1.undoSelectBrowser(rightMeta.id);
    await s1.undoContinue();
    await s1.undoRemove();
    await s1.connectFel();
    expect(s1.store.state.screen).toBe('error');
    expect(Buffer.from(panel.copyA()).equals(stockUbootA)).toBe(false);
    s1.close();

    // 2. Another browser (no fingerprint): connects via autoLoader (hadTemporaryLoader === true),
    // stops safely without removing temporary loader, then closes the page while Kiln is asking!
    const s2 = makeSession();
    await s2.openUndo();
    await new Promise((r) => setTimeout(r));
    await s2.undoSelectBrowser(wrongMeta.id); // also test picking the wrong backup first
    await s2.undoContinue();
    await s2.undoSkipRemove();
    await s2.connectFel();
    expect(s2.store.state.screen).toBe('error');
    expect(s2.store.state.failure?.bootCheckStop?.interrupted).toBeFalsy();
    expect(s2.store.state.failure?.bootCheckStop?.loaderKept).toBe(true);
    expect(s2.store.state.failure?.happened).toContain('screen stays dark until the restore is finished');
    expect(s2.store.state.log.some((l) => l.includes(LOADER_KEPT))).toBe(true);
    expect(Buffer.from(panel.copyA()).equals(stockUbootA)).toBe(false);
    const bootBeforeClose = new Uint8Array(panel.part('boot'));
    s2.close(); // user closes the tab while Kiln asks!
    expect(Buffer.from(panel.copyA()).equals(stockUbootA)).toBe(false);
    expect(Buffer.from(panel.part('boot')).equals(bootBeforeClose)).toBe(true);

    // 3. New visit reaches Loader without a resistor, stops on wrong backup, chooses another backup
    // from the open recovery session (no new Loader entry!), and finishes with two-step override on the same link!
    const s3 = makeSession();
    await s3.openUndo();
    await new Promise((r) => setTimeout(r));
    await s3.undoSelectBrowser(wrongMeta.id);
    await s3.undoContinue();
    await s3.undoSkipRemove();
    await s3.connectFel();
    expect(s3.store.state.screen).toBe('error');
    expect(s3.store.state.failure?.bootCheckStop?.loaderKept).toBe(true);

    const felBeforeSwitch = requestFelCalls;
    await s3.undo(); // "Choose another backup" keeps the open Loader link
    expect(s3.store.state.screen).toBe('undo');
    await s3.undoSelectBrowser(rightMeta.id);
    await s3.undoContinue(); // runs right on the open link -> stops on half-written boot without fingerprint
    expect(requestFelCalls).toBe(felBeforeSwitch);
    expect(s3.store.state.screen).toBe('error');
    expect(s3.store.state.failure?.bootCheckStop?.loaderKept).toBe(true);

    // Two-step "Restore this one anyway" finishes right on the open link (still zero extra requestFel calls)
    await s3.undoRestoreAnyway();
    expect(requestFelCalls).toBe(felBeforeSwitch);
    expect(s3.store.state.screen).toBe('done');
    expect(Buffer.from(panel.part('boot')).equals(stockBoot)).toBe(true);
    expect(Buffer.from(panel.copyA()).equals(stockUbootA)).toBe(true);
    s3.close();

    // 4. Another healthy panel (stock Copy A, healthy boot, wrong backup) STILL restores stock Copy A & reboots!
    const s4 = makeSession();
    await s4.openUndo();
    await new Promise((r) => setTimeout(r));
    await s4.undoSelectBrowser(wrongMeta.id);
    await s4.undoContinue();
    await s4.undoSkipRemove();
    await s4.connectFel();
    expect(s4.store.state.screen).toBe('error');
    expect(s4.store.state.failure?.bootCheckStop?.loaderKept).toBeFalsy();
    expect(s4.store.state.log.some((l) => l.includes(LOADER_PUT_BACK))).toBe(true);
    expect(s4.store.state.log.some((l) => l.includes(LOADER_KEPT))).toBe(false);
    expect(Buffer.from(panel.copyA()).equals(stockUbootA)).toBe(true);
    s4.close();
  });
});

describe('real S1 recipe: "Use matching backup" prefers clean original over flags-3 copy', () => {
  it('offers the clean flags-0 backup rather than the newer flags-3 half-finished copy for the panel firmware', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-r3-p4-db');
    const stockSplash = bootResource(otherBootlogo());
    const makeBoot = (v: number) => { const b = demoBootImage(64 << 10); b[64] = v; return b; };
    const makeVb = (seed: number, flags = 0) => {
      const v = new Uint8Array(4096);
      v.set(new TextEncoder().encode('AVB0'), 0);
      v[256] = seed;
      return flags ? withVbmetaFlags(v, flags) : v;
    };
    const save = async (id: string, created: string, firmware: string | undefined, boot: Uint8Array, vbmeta: Uint8Array) => {
      const files = await Promise.all([
        backupFile('boot', boot),
        backupFile('vbmeta', vbmeta),
        backupFile('bootloader', stockSplash),
      ]);
      const meta: BackupMeta = {
        id, created, ...(firmware ? { firmware } : {}), bootWasPatched: false,
        files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
      };
      await store.save(meta, files);
      return meta;
    };

    const boot46 = makeBoot(0x46);
    const vb46 = makeVb(0x46, 0);
    // Real-world case: the first install stopped after vbmeta (before Android booted, so firmware was never recorded).
    // The second install finished and recorded firmware '4.6.20', leaving a flags-3 vbmeta copy.
    const clean46 = await save('s1-backup-20261210-100000', '2026-12-10T10:00:00Z', undefined, boot46, vb46);
    await save('s1-backup-20261210-100500', '2026-12-10T10:05:00Z', '4.6.20', boot46, withVbmetaFlags(vb46, 3));
    const other45 = await save('s1-backup-20261220-164500', '2026-12-20T16:45:00Z', '4.5.80', makeBoot(0x45), makeVb(0x45, 0));

    let giveBackCalled = false;
    const session = new Session({
      recipe: s1Plus,
      frame: { ...s1PlusUi, recipe: s1Plus, giveBack: async () => { giveBackCalled = true; return { app: 'removed' as const, note: '' }; } },
      requestFel: () => new Promise(() => {}),
      asset: async () => new Uint8Array(0),
      hasAsset: async () => false,
      backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      sleep: async () => {},
      devices: {
        knownFastboot: async () => undefined,
        requestFastboot: () => new Promise(() => {}),
        knownAdb: async () => undefined,
        requestAdb: async () => ({
          run: async (cmd: string) => (cmd.startsWith('getprop ') ? { out: '4.6.20\n', code: 0 } : { out: '', code: 0 }),
          push: async () => {},
        }),
      },
    });

    await session.openUndo();
    await new Promise((r) => setTimeout(r));
    expect(session.store.state.undo.selectedId).toBe(other45.id);
    await session.undoContinue();
    await session.undoRemove();

    expect(giveBackCalled).toBe(false);
    expect(session.store.state.undo.firmwareMismatch).toEqual({
      panel: '4.6.20',
      backup: '4.5.80',
      matchingId: clean46.id,
    });

    const matchingId = session.store.state.undo.firmwareMismatch?.matchingId;
    expect(matchingId).toBe(clean46.id);
    if (matchingId) await session.undoUseMatchingBackup(matchingId);
    expect(session.store.state.undo.selectedId).toBe(clean46.id);
    expect(session.store.state.undo.firmwareMismatch).toBeUndefined();
    session.close();
  });
});

describe('compareBoot preserves cmdline and extra_cmdline across real recipe fixtures', () => {
  const enc = new TextEncoder();
  const withCmdlines = (boot: Uint8Array): Uint8Array => {
    const out = boot.slice();
    out.set(enc.encode('console=ttyFIQ0 androidboot.hardware=rk30board'), 64);
    out.set(enc.encode('buildvariant=user androidboot.selinux=permissive'), 608);
    return out;
  };
  const anyAsset = async (name: string) => {
    const known = GEN2_ASSETS[name];
    if (known) return known;
    if (name.endsWith('-rc')) return ROOT_FILES.rc;
    if (name.endsWith('-frame-sh')) return ROOT_FILES.frameSh;
    if (name.endsWith('-verify')) return ROOT_FILES.verify;
    if (name.endsWith('-ncp')) return ROOT_FILES.ncp;
    if (name.endsWith('-rcp')) return ROOT_FILES.rcp;
    if (name.endsWith('-router')) return ROOT_FILES.router;
    if (name === 'bundle-keys') return ROOT_FILES.bundleKeys;
    return enc.encode('#!/system/bin/sh\n');
  };

  it.each([
    ['shelly-wall-display-xl', async () => {
      const stock = withCmdlines((await fakeXl({ layout: XL_SIM })).boot);
      const recipe = xlRecipe({ layout: XL_SIM, busybox: async () => ARM64_BUSYBOX, patch: realPatch });
      return { stock, recipe };
    }],
    ['shelly-wall-display-x1i', async () => {
      const stock = withCmdlines((await fakeX1i({ layout: X1I_SIM })).boot);
      const recipe = x1iRecipe({ layout: X1I_SIM, busybox: async () => ARM64_BUSYBOX, patch: realPatch });
      return { stock, recipe };
    }],
    ['shelly-wall-display-x2i', async () => {
      const stock = withCmdlines((await fakeX2i({ layout: X2I_SIM })).boot);
      const recipe = x2iRecipe({ layout: X2I_SIM, busybox: async () => ARM64_BUSYBOX, patch: realPatch });
      return { stock, recipe };
    }],
    ['sonoff-nspanel-pro-120', async () => {
      const stock = withCmdlines((await fakeNspanel({ layout: NSPANEL_SIM })).part('boot'));
      const recipe = nspanelRecipe({ layout: NSPANEL_SIM, busybox: async () => ARM64_BUSYBOX, patch: realPatch });
      return { stock, recipe };
    }],
    ['sonoff-nspanel-pro-gen2', async () => {
      const stock = withCmdlines((await fakeGen2({ layout: SIM_LAYOUT })).part('boot'));
      const recipe = gen2Recipe({ layout: SIM_LAYOUT, busybox: async () => ARM64_BUSYBOX, patch: realPatch });
      return { stock, recipe };
    }],
    ['dahua-vth5341g', async () => {
      const stock = withCmdlines((await fakeVth({ layout: DAHUA_SIM })).boot);
      const recipe = vthRecipe({ layout: DAHUA_SIM, busybox: async () => ARM64_BUSYBOX, patch: realPatch });
      return { stock, recipe };
    }],
  ])('%s: real recipe.patchBoot keeps cmdline and extra_cmdline identical to stock', async (_name, load) => {
    const { stock, recipe } = await load();
    const patched = await recipe.patchBoot({
      backup: new Map([['boot', stock]]),
      asset: anyAsset,
      hasAsset: async () => false,
      adbPublicKey: 'QAAAA test@example',
      branding: false,
      log: () => {},
    });
    expect(recipe.backup.compareBoot).toBeTypeOf('function');
    expect(await recipe.backup.compareBoot?.(patched, stock)).toEqual({ status: 'match', stockAlready: false });

    const diffCmdline = patched.slice();
    diffCmdline[64] = (diffCmdline.at(64) ?? 0) ^ 0x01;
    expect(await recipe.backup.compareBoot?.(diffCmdline, stock)).toMatchObject({ status: 'mismatch', diffs: ['cmdline'] });

    const diffExtra = patched.slice();
    diffExtra[608] = (diffExtra.at(608) ?? 0) ^ 0x01;
    expect(await recipe.backup.compareBoot?.(diffExtra, stock)).toMatchObject({ status: 'mismatch', diffs: ['cmdline'] });
  });
});

describe('Shelly XL checkpoint reuse and storage-full error page through Session (#5179)', () => {
  const storageFix = "Your browser couldn't store it. Make sure this isn't a private window, and free up some space on this computer. Then put your panel back in recovery mode and try again.";

  it('no copy + full store stops with zero USB writes and the storage fix page on Install and Undo, with matching announcement and failureLog', async () => {
    for (const flowKind of ['install', 'undo'] as const) {
      const panel = await fakeXl({ layout: XL_SIM });
      const stockCopyA = new Uint8Array(panel.copyA());
      const stockCopyB = new Uint8Array(panel.copyB());
      const recipe = xlRecipe({ layout: XL_SIM, busybox: async () => ARM64_BUSYBOX, patch: realPatch });
      const frame = { ...xlFrame, recipe };
      const fullStore = {
        save: async () => { throw new DOMException('Quota exceeded', 'QuotaExceededError'); },
        files: async () => [],
        list: async () => [],
        original: async () => undefined,
      };
      const session = new Session({
        recipe,
        frame,
        requestFel: async () => new RockUsbLoader(panel.device),
        asset: async (n) => (n.endsWith('-rc') ? ROOT_FILES.rc : n.endsWith('-frame-sh') ? ROOT_FILES.frameSh : new Uint8Array(16)),
        hasAsset: async () => false,
        backups: fullStore,
        loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
        sleep: async () => {},
        devices: {
          knownFastboot: async () => undefined,
          requestFastboot: async () => RockUsbInstaller.open(panel.device, XL_SIM, xlTemporaryLoader),
          knownAdb: async () => undefined,
          requestAdb: async () => ({ run: async () => ({ out: '', code: 0 }), push: async () => {} }),
        },
      });
      registry.set({ name: frame.name, base: '/shelly-wall-display-xl', frame, session });

      if (flowKind === 'undo') {
        // Confirm an Undo backup whose uboot_a differs from this panel so reuse misses and save must run
        const wrongLoader = new Uint8Array(stockCopyB.length).fill(0x55);
        const sPriv = session as unknown as {
          confirmedUndo?: { id?: string; firmware?: string; files: Map<string, Uint8Array> };
        };
        sPriv.confirmedUndo = { id: 'other-backup', files: new Map([['boot', panel.boot], ['uboot_a', wrongLoader]]) };
        session.store.dispatch({ type: 'go', screen: 'connect', flow: 'undo' });
      }

      await session.connectFel();
      expect(session.store.state.screen).toBe('error');
      expect(Buffer.from(panel.copyA()).equals(stockCopyA)).toBe(true);
      expect(Buffer.from(panel.copyB()).equals(stockCopyB)).toBe(true);
      expect(panel.device.resetLog).toEqual([]);

      const adv = failureAdvice(session.store.state, 'win', frame, englishKilnT, (x) => x, true);
      expect(adv.title).toBe('Kiln couldn’t save a copy of your panel’s startup software');
      expect(adv.primaryAction).toBe('retry');
      expect(adv.fix).toBe(storageFix);
      expect(adv.announceBody).toContain(storageFix);

      // Leave the error screen so registry.lastFailure captures it, and confirm failureLog carries the same words
      session.store.dispatch({ type: 'go', screen: 'connect', flow: flowKind });
      const last = registry.lastFailure();
      expect(last).toBeDefined();
      if (last) {
        const exported = failureLog(last);
        expect(exported).toContain('Kiln couldn’t save a copy of your panel’s startup software');
        expect(exported).toContain(storageFix);
      }
      session.close();
    }
  });

  it('a second connect reuses the loader copy in the real browser store instead of saving another', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('xl-reuse-db');
    const panel = await fakeXl({ layout: XL_SIM });
    const stockLoader = new Uint8Array(panel.copyB());
    const recipe = xlRecipe({ layout: XL_SIM, busybox: async () => ARM64_BUSYBOX, patch: realPatch });
    const frame = { ...xlFrame, recipe };
    const session = new Session({
      recipe,
      frame,
      requestFel: async () => new RockUsbLoader(panel.device),
      asset: async () => new Uint8Array(16),
      hasAsset: async () => false,
      backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      sleep: async () => {},
      devices: {
        knownFastboot: async () => (panel.device.unlocked ? RockUsbInstaller.open(panel.device, XL_SIM, xlTemporaryLoader) : undefined),
        requestFastboot: async () => RockUsbInstaller.open(panel.device, XL_SIM, xlTemporaryLoader),
        knownAdb: async () => undefined,
        requestAdb: async () => ({ run: async () => ({ out: '', code: 0 }), push: async () => {} }),
      },
    });
    // The chosen backup carries another loader, so its own copy can't stand in and the restore is refused after connecting.
    const otherLoader = new Uint8Array(stockLoader.length).fill(0x55);
    const connect = async () => {
      const priv = session as unknown as { confirmedUndo?: { id?: string; files: Map<string, Uint8Array> } };
      priv.confirmedUndo = { id: 'other-backup', files: new Map([['boot', panel.boot], ['uboot_a', otherLoader]]) };
      session.store.dispatch({ type: 'go', screen: 'connect', flow: 'undo' });
      await session.connectFel();
      expect(session.store.state.screen).toBe('error');
    };
    await connect();
    const saved = await store.list();
    expect(saved.map((m) => m.checkpoint)).toEqual([true]);
    await connect();
    expect(await store.list()).toEqual(saved);
    expect(Buffer.from(panel.copyB()).equals(stockLoader)).toBe(true);
    session.close();
  });

  it('full store + Undo with a backup carrying the same loader reuses it and completes restore with zero saves', async () => {
    const panel = await fakeXl({ layout: XL_SIM });
    const stockBoot = new Uint8Array(panel.boot);
    const stockUbootA = new Uint8Array(panel.copyA());
    const recipe = xlRecipe({ layout: XL_SIM, busybox: async () => ARM64_BUSYBOX, patch: realPatch });
    const frame = { ...xlFrame, recipe };
    let saveCalls = 0;
    const fullStore = {
      save: async () => { saveCalls++; throw new DOMException('Quota exceeded', 'QuotaExceededError'); },
      files: async () => [],
      list: async () => { throw new Error('storage blocked'); },
      original: async () => undefined,
    };
    const session = new Session({
      recipe,
      frame,
      requestFel: async () => new RockUsbLoader(panel.device),
      asset: async () => new Uint8Array(16),
      hasAsset: async () => false,
      backups: fullStore,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      sleep: async () => {},
      devices: {
        knownFastboot: async () => (panel.device.unlocked ? RockUsbInstaller.open(panel.device, XL_SIM, xlTemporaryLoader) : undefined),
        requestFastboot: async () => RockUsbInstaller.open(panel.device, XL_SIM, xlTemporaryLoader),
        knownAdb: async () => undefined,
        requestAdb: async () => ({ run: async () => ({ out: '', code: 0 }), push: async () => {} }),
      },
    });

    const sPriv = session as unknown as {
      confirmedUndo?: { id?: string; firmware?: string; files: Map<string, Uint8Array> };
    };
    sPriv.confirmedUndo = { id: 'zip-backup', files: new Map([['boot', stockBoot], ['uboot_a', stockUbootA]]) };
    session.store.dispatch({ type: 'undo', patch: { depth: 'keep', skipped: true, tried: true, ready: true } });
    session.store.dispatch({ type: 'go', screen: 'connect', flow: 'undo' });

    await session.connectFel();
    expect(session.store.state.screen).toBe('done');
    expect(saveCalls).toBe(0);
    expect(Buffer.from(panel.copyA()).equals(stockUbootA)).toBe(true);
    expect(Buffer.from(panel.copyB()).equals(stockUbootA)).toBe(true);
    session.close();
  });
});

describe('real X2i and XL recipes: Restore anyway / Try again after LOADER_PUT_BACK and real-recipe stop-point rows', () => {
  it('X2i: after boot mismatch puts loader back and clears appsBack, "Restore this one anyway" goes to undo-remove (not connect), keeps bound override across Remove Glassworks, and finishes to Done', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('x2i-restore-anyway-remove-db');
    const panel = await fakeX2i({ layout: X2I_SIM });
    const stockBoot = new Uint8Array(panel.boot);
    const stockUbootA = new Uint8Array(panel.copyA());
    // Different kernel byte -> compareBoot returns mismatch while Copy B matches.
    const otherBoot = new Uint8Array(stockBoot);
    otherBoot[2048 + 64] = (otherBoot.at(2048 + 64) ?? 0) ^ 0xff;
    const files = await Promise.all([
      backupFile('boot', otherBoot),
      backupFile('uboot_a', stockUbootA),
    ]);
    await store.save({
      id: 'shelly-x2i-backup-20261220-164500',
      created: '2026-12-20T16:45:00Z',
      bootWasPatched: false,
      files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
    }, files);

    let giveBackCalls = 0;
    const recipe = x2iRecipe({ layout: X2I_SIM, busybox: async () => ARM64_BUSYBOX, patch: realPatch });
    const frame = {
      ...x2iFrame,
      recipe,
      giveBack: async () => {
        giveBackCalls += 1;
        return { app: 'removed' as const, inRecovery: true, note: 'Glassworks is removed and the panel is restarting into recovery mode.' };
      },
    };
    const session = new Session({
      recipe,
      frame,
      requestFel: async () => new RockUsbLoader(panel.device),
      asset: async () => new Uint8Array(16),
      hasAsset: async () => false,
      backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      sleep: async () => {},
      devices: {
        knownFastboot: async () => (panel.device.unlocked ? RockUsbInstaller.open(panel.device, X2I_SIM, x2iTemporaryLoader) : undefined),
        requestFastboot: async () => RockUsbInstaller.open(panel.device, X2I_SIM, x2iTemporaryLoader),
        knownAdb: async () => undefined,
        requestAdb: async () => ({ run: async () => ({ out: 'vJenna.7e9d5e6\n', code: 0 }), push: async () => {}, close: async () => {} }),
      },
    });
    try {
      await session.openUndo();
      await session.undoContinue();
      await session.undoRemove();
      expect(giveBackCalls).toBe(1);
      expect(session.store.state.screen).toBe('connect');

      // Mismatch puts original loader back and clears appsBack/inRecovery.
      await session.connectFel();
      expect(session.store.state.screen).toBe('error');
      expect(session.store.state.putBack).toBe(true);
      expect(session.store.state.undo.appsBack).toBe(false);
      expect(session.store.state.undo.inRecovery).toBe(false);
      expect(Buffer.from(panel.copyA()).equals(stockUbootA)).toBe(true);

      // Confirm "Restore this one anyway": with no open link and appsBack false, must go to undo-remove!
      await session.undoRestoreAnyway();
      expect(session.store.state.screen).toBe('undo-remove');

      // Running Remove Glassworks again preserves the bound override for this exact backup & installed boot.
      await session.undoRemove();
      expect(giveBackCalls).toBe(2);
      expect(session.store.state.screen).toBe('connect');

      await session.connectFel();
      expect(session.store.state.screen).toBe('done');
      expect(Buffer.from(panel.part('boot')).equals(otherBoot)).toBe(true);
      expect(Buffer.from(panel.copyA()).equals(stockUbootA)).toBe(true);
    } finally {
      session.close();
    }
  });

  it('XL: after two boot-read failures put loader back and clear appsBack, "Try again" goes to undo-remove (not connect) and finishes to Done', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('xl-try-again-remove-db');
    const panel = await fakeXl({ layout: XL_SIM });
    const stockBoot = new Uint8Array(panel.boot);
    const stockUbootA = new Uint8Array(panel.copyA());
    const files = await Promise.all([
      backupFile('boot', stockBoot),
      backupFile('uboot_a', stockUbootA),
    ]);
    await store.save({
      id: 'shelly-xl-backup-20261220-164500',
      created: '2026-12-20T16:45:00Z',
      bootWasPatched: false,
      firmware: '2.8.0',
      files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
    }, files);

    let giveBackCalls = 0;
    let failBootReads = 2;
    const recipe = xlRecipe({ layout: XL_SIM, busybox: async () => ARM64_BUSYBOX, patch: realPatch });
    const frame = {
      ...xlFrame,
      recipe,
      giveBack: async () => {
        giveBackCalls += 1;
        return { app: 'removed' as const, inRecovery: true, note: 'Glassworks is removed and the panel is restarting into recovery mode.' };
      },
    };
    const openLink = async () => {
      const link = await RockUsbInstaller.open(panel.device, XL_SIM, xlTemporaryLoader);
      const origRead = link.readPartition.bind(link);
      link.readPartition = async (part, onProgress) => {
        if (part === 'boot' && failBootReads > 0) {
          failBootReads -= 1;
          throw new Error('transfer error: transient USB read failure');
        }
        return origRead(part, onProgress);
      };
      return link;
    };
    const session = new Session({
      recipe,
      frame,
      requestFel: async () => new RockUsbLoader(panel.device),
      asset: async () => new Uint8Array(16),
      hasAsset: async () => false,
      backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      sleep: async () => {},
      devices: {
        knownFastboot: async () => (panel.device.unlocked ? openLink() : undefined),
        requestFastboot: async () => openLink(),
        knownAdb: async () => undefined,
        requestAdb: async () => ({ run: async () => ({ out: '2.8.0\n', code: 0 }), push: async () => {}, close: async () => {} }),
      },
    });
    try {
      await session.openUndo();
      await session.undoContinue();
      await session.undoRemove();
      expect(giveBackCalls).toBe(1);

      // Two boot reads fail -> loader is put back, appsBack & inRecovery cleared.
      await session.connectFel();
      expect(session.store.state.screen).toBe('error');
      expect(session.store.state.putBack).toBe(true);
      expect(session.store.state.undo.appsBack).toBe(false);
      expect(session.store.state.undo.inRecovery).toBe(false);
      expect(Buffer.from(panel.copyA()).equals(stockUbootA)).toBe(true);

      // Clicking "Try again" (retryConnection) must go back to undo-remove so Shelly's launcher is re-enabled!
      session.retryConnection();
      expect(session.store.state.screen).toBe('undo-remove');

      await session.undoRemove();
      expect(giveBackCalls).toBe(2);
      expect(session.store.state.screen).toBe('connect');

      await session.connectFel();
      expect(session.store.state.screen).toBe('done');
      expect(Buffer.from(panel.part('boot')).equals(stockBoot)).toBe(true);
      expect(Buffer.from(panel.copyA()).equals(stockUbootA)).toBe(true);
    } finally {
      session.close();
    }
  });

  it.each([
    {
      name: 'real X2i recipe / whole-boot mismatch -> LOADER_PUT_BACK restores stock Copy A, clears flags, next=undo-remove',
      which: 'x2i' as const,
      stop: 'mismatch' as const,
      wantAppsBack: false,
      wantInRecovery: false,
      wantBootWriteStarted: false,
      wantNextScreen: 'undo-remove' as const,
      wantStockCopyA: true,
    },
    {
      name: 'real X2i recipe / first-chunk-before-progress -> keeps temporary loader & flags, next=connect',
      which: 'x2i' as const,
      stop: 'before-progress' as const,
      wantAppsBack: true,
      wantInRecovery: true,
      wantBootWriteStarted: true,
      wantNextScreen: 'connect' as const,
      wantStockCopyA: false,
    },
    {
      name: 'real XL recipe / cut during uboot_a (Copy A) -> keeps flags & bootWriteStarted, next=connect',
      which: 'xl' as const,
      stop: 'during-uboot-a' as const,
      wantAppsBack: true,
      wantInRecovery: true,
      wantBootWriteStarted: true,
      wantNextScreen: 'connect' as const,
      wantStockCopyA: false,
    },
  ])('stop-point matrix (real recipe): $name', async (c) => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore(`real-matrix-${c.which}-${c.stop}-db`);
    const isX2i = c.which === 'x2i';
    const panel = isX2i ? await fakeX2i({ layout: X2I_SIM }) : await fakeXl({ layout: XL_SIM });
    const stockBoot = new Uint8Array(panel.boot);
    const stockUbootA = new Uint8Array(panel.copyA());
    const backupBoot = c.stop === 'mismatch'
      ? (() => { const b = new Uint8Array(stockBoot); b[2048 + 64] = (b.at(2048 + 64) ?? 0) ^ 0xff; return b; })()
      : stockBoot;
    const files = await Promise.all([
      backupFile('boot', backupBoot),
      backupFile('uboot_a', stockUbootA),
    ]);
    await store.save({
      id: `${c.which}-backup-20261220-164500`,
      created: '2026-12-20T16:45:00Z',
      bootWasPatched: false,
      firmware: '2.8.0',
      files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
    }, files);

    const layout = isX2i ? X2I_SIM : XL_SIM;
    const tempLoader = isX2i ? x2iTemporaryLoader : xlTemporaryLoader;
    const recipe = isX2i
      ? x2iRecipe({ layout: X2I_SIM, busybox: async () => ARM64_BUSYBOX, patch: realPatch })
      : xlRecipe({ layout: XL_SIM, busybox: async () => ARM64_BUSYBOX, patch: realPatch });
    const baseFrame = isX2i ? x2iFrame : xlFrame;
    const frame = {
      ...baseFrame,
      recipe,
      giveBack: async () => ({ app: 'removed' as const, inRecovery: true, note: 'Glassworks is removed.' }),
    };
    const openLink = async () => {
      const link = await RockUsbInstaller.open(panel.device, layout, tempLoader);
      const origFlash = link.flashVerified.bind(link);
      link.flashVerified = async (part, data, onProgress) => {
        if (c.stop === 'before-progress' && part === 'boot') {
          throw new Error('transfer error: the device was disconnected');
        }
        if (c.stop === 'during-uboot-a' && part === 'uboot_a') {
          onProgress?.('write', 1024, data.length);
          throw new Error('transfer error: the device was disconnected');
        }
        return origFlash(part, data, onProgress);
      };
      return link;
    };
    const session = new Session({
      recipe,
      frame,
      requestFel: async () => new RockUsbLoader(panel.device),
      asset: async () => new Uint8Array(16),
      hasAsset: async () => false,
      backups: store,
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      sleep: async () => {},
      devices: {
        knownFastboot: async () => (panel.device.unlocked ? openLink() : undefined),
        requestFastboot: async () => openLink(),
        knownAdb: async () => undefined,
        requestAdb: async () => ({ run: async () => ({ out: '2.8.0\n', code: 0 }), push: async () => {}, close: async () => {} }),
      },
    });
    try {
      await session.openUndo();
      await session.undoContinue();
      await session.undoRemove();
      await session.connectFel();

      expect(session.store.state.screen).toBe('error');
      expect(session.store.state.undo.appsBack).toBe(c.wantAppsBack);
      expect(session.store.state.undo.inRecovery).toBe(c.wantInRecovery);
      expect(Boolean(session.store.state.undo.bootWriteStarted)).toBe(c.wantBootWriteStarted);
      expect(Buffer.from(panel.copyA()).equals(stockUbootA)).toBe(c.wantStockCopyA);

      await session.openUndo();
      await session.undoContinue();
      expect(session.store.state.screen).toBe(c.wantNextScreen);
    } finally {
      session.close();
    }
  });
});
