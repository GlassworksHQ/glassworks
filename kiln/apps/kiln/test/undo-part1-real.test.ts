// Real-engine Part 1 tests (node environment — real bootpatch WASM & real Gen 2 RockUSB loader/Copy B/put-back):
// - Point 13: confirmedUndo snapshot means a pending read cannot swap what restore() writes
// - Point 14: real Gen 2 Copy B refusal -> loader put-back -> Choose another backup -> keeps appsBack -> restores right backup
// - Point 15: failed post-save read-back through Session never sets s.backup or claims a saved backup on Error
// - Point 18: setFirmware hanging or rejecting during a real install never stalls or fails setupPhase('settings')
// - Point 19a: real install with knownAdbCount() > 1 skips recording firmware
// - DeepSeek checks: multi-backup refused path with REAL isMagiskPatched on a really patched boot image;
//   firmwareProps order & fallback across frames (including X1i/X2i incremental-first).
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import type { PanelShell } from '@glassworks/adb';
import { isMagiskPatched, patchBootImage, type MagiskBinaries, type PatchInput } from '@glassworks/bootpatch';
import { elf, pattern } from '@glassworks/bootpatch/synth';
import {
  BackupIntegrityError, BackupStore, LOADER_PUT_BACK, RockUsbInstaller, RockUsbLoader,
  backupFile, readFirmwareVersion, type BackupMeta,
} from '@glassworks/kiln-core';
import { RockUsbDevice } from '@glassworks/rockusb';
import { SIM_LAYOUT, gen2Recipe, temporaryLoader } from '@glassworks/sonoff-nspanel-pro-gen2-installer';
import { ARM64_BUSYBOX, ROOT_FILES, fakeGen2 } from '@glassworks/sonoff-nspanel-pro-gen2-installer/fakes';
import { kilnFrame as gen2Frame } from '@glassworks/sonoff-nspanel-pro-gen2-installer/kiln';
import { kilnFrame as x1iFrame } from '@glassworks/shelly-wall-display-x1i-installer/kiln';
import { kilnFrame as x2iFrame } from '@glassworks/shelly-wall-display-x2i-installer/kiln';
import { kilnFrame as panel120Frame } from '@glassworks/sonoff-nspanel-pro-120-installer/kiln';
import { kilnFrame as dahuaFrame } from '@glassworks/dahua-vth5341g-installer/kiln';
import { installFakeIdb } from '../../../packages/kiln-core/test/fakeIdb';
import { Session } from '../src/wizard/session';
import { initial } from '../src/wizard/state';
import { failureAdvice, englishKilnT } from '../src/wizard/truth';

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

/** Permitted adb devices plugged in while the installed panel restarts, then once it has answered. */
function adbCounts(restarting: number, back: number): () => Promise<number> {
  let asked = 0;
  return async () => (asked++ === 0 ? restarting : back);
}

function makeGen2Harness(panel: Awaited<ReturnType<typeof fakeGen2>>, store: BackupStore, opts?: {
  adbPanel?: PanelShell;
  knownAdbCount?: () => Promise<number>;
  giveBack?: () => Promise<{ app: 'removed'; note: string; inRecovery?: boolean }>;
  failReadBack?: boolean;
}) {
  const recipe = gen2Recipe({ layout: SIM_LAYOUT, busybox: async () => ARM64_BUSYBOX, patch: realPatch });
  const frame = {
    ...gen2Frame,
    recipe,
    ...(opts?.giveBack ? { giveBack: opts.giveBack } : {}),
  };
  const loader = () => new RockUsbLoader(panel.device);
  const installer = () => RockUsbInstaller.open(panel.device, SIM_LAYOUT, temporaryLoader);
  const backups = opts?.failReadBack
    ? {
        save: store.save.bind(store),
        original: store.original.bind(store),
        originals: store.originals.bind(store),
        list: store.list.bind(store),
        setFirmware: store.setFirmware.bind(store),
        files: async (meta: BackupMeta) => {
          if (!meta.checkpoint) throw new BackupIntegrityError(`backup ${meta.id}'s boot does not match its checksum (damaged)`);
          return store.files(meta);
        },
      }
    : store;
  const session = new Session({
    recipe,
    frame,
    requestFel: async () => loader(),
    asset: async (n) => GEN2_ASSETS[n] ?? new Uint8Array(16),
    hasAsset: async (n) => n in GEN2_ASSETS,
    backups,
    loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
    sleep: async () => {},
    devices: {
      knownFastboot: async () => (panel.device.unlocked ? installer() : undefined),
      requestFastboot: async () => installer(),
      knownAdb: async () => opts?.adbPanel,
      ...(opts?.knownAdbCount ? { knownAdbCount: opts.knownAdbCount } : {}),
      requestAdb: async () => opts?.adbPanel ?? ({ run: async () => ({ out: '', code: 0 }), push: async () => {} } as PanelShell),
    },
  });
  return { session, recipe, frame };
}

async function saveGen2Backup(
  store: BackupStore,
  id: string,
  created: string,
  parts: Record<string, Uint8Array>,
  bootWasPatched = false,
) {
  const files = await Promise.all(Object.entries(parts).map(([p, d]) => backupFile(p, d)));
  const meta: BackupMeta = {
    id, created, bootWasPatched,
    files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
  };
  await store.save(meta, files);
  return { meta, files };
}

describe('Real-engine Part 1 checks (#5146 fix round 1)', () => {
  // The boot image of an installed panel, patched once with the real recipe. Tests only read it.
  let patchedBoot: Uint8Array;
  beforeAll(async () => {
    const panel = await fakeGen2({ layout: SIM_LAYOUT });
    const recipe = gen2Recipe({ layout: SIM_LAYOUT, busybox: async () => ARM64_BUSYBOX, patch: realPatch });
    patchedBoot = await recipe.patchBoot({
      backup: new Map([['boot', new Uint8Array(panel.part('boot'))]]),
      asset: async (n) => GEN2_ASSETS[n] ?? new Uint8Array(16),
      hasAsset: async (n) => n in GEN2_ASSETS,
      adbPublicKey: 'QAAAA test@example',
      branding: false,
      log: () => {},
    });
    expect(await isMagiskPatched(patchedBoot)).toBe(true);
  });

  it('Point 14 (real Gen 2 recipe with loader write, Copy B check, and put-back): after Copy B refuses wrong panel backup and restarts, user picks right backup, re-runs Remove Glassworks, and restores', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('gen2-point14-db');
    const panel = await fakeGen2({ layout: SIM_LAYOUT });
    const stockBoot = new Uint8Array(panel.part('boot'));
    const stockUbootA = new Uint8Array(panel.copyA());

    // Simulate an installed panel: write a distinct patched boot onto the panel while keeping stock Copy B
    await new RockUsbDevice(panel.device).writeLba(SIM_LAYOUT.parts.boot!.startLba, patchedBoot);
    expect(Buffer.from(panel.part('boot')).equals(patchedBoot)).toBe(true);

    // Older backup A belongs to THIS panel (matching Copy B uboot_a).
    const rightBackup = await saveGen2Backup(store, 'sonoff-gen2-backup-20261110-090000', '2026-11-10T09:00:00Z', {
      boot: stockBoot,
      uboot_a: stockUbootA,
    });
    // Newer backup B belongs to ANOTHER Gen 2 panel (different uboot_a that Copy B check will refuse!).
    const wrongUbootA = new Uint8Array(stockUbootA);
    wrongUbootA[64]! ^= 0xff;
    const wrongBackup = await saveGen2Backup(store, 'sonoff-gen2-backup-20261220-164500', '2026-12-20T16:45:00Z', {
      boot: stockBoot,
      uboot_a: wrongUbootA,
    });

    const giveBack = vi.fn(async () => ({ app: 'removed' as const, note: 'Glassworks is removed.', inRecovery: true }));
    const { session, frame } = makeGen2Harness(panel, store, { giveBack });
    await session.openUndo();
    await new Promise((r) => setTimeout(r)); // adb key loads
    expect(session.store.state.undo.selectedId).toBe(wrongBackup.meta.id);

    // Step 1 -> Step 2 -> Remove Glassworks (appsBack = true) -> Step 3 (Recovery)
    await session.undoContinue();
    await session.undoRemove();
    expect(session.store.state.undo.appsBack).toBe(true);
    expect(session.store.state.screen).toBe('connect');

    // Connect with wrongBackup -> real Gen 2 Copy B check refuses it, puts stock loader back, and restarts into Android!
    await session.connectFel();
    expect(session.store.state.screen).toBe('error');
    expect(session.store.state.failure?.raw).toContain('Copy B');
    // Stock loader was put back and boot was NOT written
    expect(Buffer.from(panel.copyA()).equals(stockUbootA)).toBe(true);
    expect(Buffer.from(panel.part('boot')).equals(patchedBoot)).toBe(true);
    // Restarting into the installed boot clears appsBack and inRecovery so unprovision runs again before writing boot!
    expect(session.store.state.undo.appsBack).toBe(false);
    expect(session.store.state.undo.inRecovery).toBe(false);
    // Error advice offers Choose another backup first, Restore by hand second
    const adv = failureAdvice(session.store.state, 'win', frame, englishKilnT, (x) => x, true);
    expect(adv.primaryAction).toBe('choose-backup');
    expect(adv.secondaryByHand).toBe(true);

    // Click Choose another backup -> switch to rightBackup -> Continue goes through Remove Glassworks again!
    await session.openUndo();
    expect(session.store.state.undo.appsBack).toBe(false);
    await session.undoSelectBrowser(rightBackup.meta.id);
    expect(session.store.state.undo.selectedId).toBe(rightBackup.meta.id);
    await session.undoContinue();
    expect(session.store.state.screen).toBe('undo-remove');
    await session.undoRemove();
    expect(giveBack).toHaveBeenCalledTimes(2);
    expect(session.store.state.screen).toBe('connect');

    // Connect and restore rightBackup -> succeeds and puts stockBoot back!
    await session.connectFel();
    expect(session.store.state.screen).toBe('done');
    expect(Buffer.from(panel.part('boot')).equals(stockBoot)).toBe(true);
    expect(Buffer.from(panel.copyA()).equals(stockUbootA)).toBe(true);
    session.close();
  });

  it('Round 2 Point 1: finished Undo clears panel state so a second Undo for panel B stops at Remove Glassworks', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('gen2-r2-point1-db');
    const panel = await fakeGen2({ layout: SIM_LAYOUT });
    const stockBoot = new Uint8Array(panel.part('boot'));
    const stockUbootA = new Uint8Array(panel.copyA());
    await saveGen2Backup(store, 'sonoff-gen2-backup-20261220-164500', '2026-12-20T16:45:00Z', {
      boot: stockBoot,
      uboot_a: stockUbootA,
    });

    const { session } = makeGen2Harness(panel, store, {
      giveBack: async () => ({ app: 'removed', note: 'Glassworks is removed.', inRecovery: true }),
    });
    // Undo panel A all the way to Done
    await session.openUndo();
    await new Promise((r) => setTimeout(r));
    await session.undoContinue();
    expect(session.store.state.screen).toBe('undo-remove');
    await session.undoRemove();
    expect(session.store.state.undo).toMatchObject({ appsBack: true, inRecovery: true, tried: true });
    expect(session.store.state.screen).toBe('connect');
    await session.connectFel();
    expect(session.store.state.screen).toBe('done');
    // Finished restore cleared all panel give-back state
    expect(session.store.state.undo).toMatchObject({ appsBack: false, tried: false });
    expect(session.store.state.undo.inRecovery).toBeFalsy();
    expect(session.store.state.undo.skipped).toBeFalsy();

    // Second Undo in the same tab (for panel B) must stop at Remove Glassworks, NOT jump to Recovery!
    await session.openUndo();
    await session.undoContinue();
    expect(session.store.state.screen).toBe('undo-remove');
    session.close();
  });

  it('Point 13: confirmedUndo snapshot ensures a pending read cannot swap what restore() writes', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('gen2-point13-db');
    const panel = await fakeGen2({ layout: SIM_LAYOUT });
    const stockBootA = new Uint8Array(panel.part('boot'));
    const stockUbootA = new Uint8Array(panel.copyA());
    // Distinct valid stock boot B (differs in unused header name byte)
    const stockBootB = new Uint8Array(stockBootA);
    stockBootB[48] = 0x5a;

    const a = await saveGen2Backup(store, 'sonoff-gen2-backup-20261110-090000', '2026-11-10T09:00:00Z', {
      boot: stockBootA,
      uboot_a: stockUbootA,
    });
    const b = await saveGen2Backup(store, 'sonoff-gen2-backup-20261220-164500', '2026-12-20T16:45:00Z', {
      boot: stockBootB,
      uboot_a: stockUbootA,
    });

    let releasePickB!: () => void;
    const origFiles = store.files.bind(store);
    const { session } = makeGen2Harness(panel, store);
    await session.openUndo();
    await session.undoSelectBrowser(a.meta.id);
    expect(session.store.state.undo.selectedId).toBe(a.meta.id);

    // Leave Backup via Continue (snapshots confirmedUndo = A) and skip Remove -> now on Connect
    await session.undoContinue();
    await session.undoSkipRemove();
    expect(session.store.state.screen).toBe('connect');

    // Even if undoFiles were replaced in memory after confirming A, restore() writes ONLY confirmedUndo (A)!
    (session as unknown as { undoFiles: Map<string, Uint8Array> }).undoFiles = new Map([['boot', stockBootB], ['uboot_a', stockUbootA]]);
    await session.connectFel();
    expect(session.store.state.screen).toBe('done');
    expect(panel.part('boot')[48]).toBe(stockBootA[48]);

    // And while a pending pick is in flight on Backup, confirmedUndo is cleared and undoContinue() refuses to advance
    await session.openUndo();
    vi.spyOn(store, 'files').mockImplementationOnce(async (meta) => {
      await new Promise<void>((r) => { releasePickB = r; });
      return origFiles(meta);
    });
    const pendingPick = session.undoSelectBrowser(a.meta.id);
    await vi.waitFor(() => expect(releasePickB).toBeDefined());
    await session.undoContinue();
    expect(session.store.state.screen).toBe('undo');
    releasePickB();
    await pendingPick;
    expect(session.store.state.undo.selectedId).toBe(a.meta.id);
    session.close();
  });

  it('Point 15: failed post-save read-back through Session puts loader back and never sets s.backup or error backup', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('gen2-point15-db');
    const panel = await fakeGen2({ layout: SIM_LAYOUT });
    const stockBoot = new Uint8Array(panel.part('boot'));
    const stockUbootA = new Uint8Array(panel.copyA());

    const { session } = makeGen2Harness(panel, store, { failReadBack: true });
    await session.connectFel();

    expect(session.store.state.screen).toBe('error');
    expect(session.store.state.backup).toBeUndefined();
    expect(session.store.state.backupSavedThisRun).toBe(false);
    expect(session.store.state.failure?.backup).toBeUndefined();
    expect(session.store.state.log.some((l) => l.includes(LOADER_PUT_BACK))).toBe(true);
    expect(Buffer.from(panel.part('boot')).equals(stockBoot)).toBe(true);
    expect(Buffer.from(panel.copyA()).equals(stockUbootA)).toBe(true);
    session.close();
  });

  // Each of the next four runs a whole simulated install, so each is its own test.
  const adbPanel: PanelShell = {
    run: async (cmd) => ({
      out: cmd === 'getprop sys.boot_completed' ? '1\n'
        : cmd === 'getprop ro.glassworks.frame.id' ? 'sonoff-nspanel-pro-gen2\n'
        : cmd === 'getprop ro.build.display.id' ? '4.7.0\n'
        : cmd === 'getprop ro.product.version' ? 'ns_relay_4.7.0\n' : '',
      code: 0,
    }),
    push: async () => {},
  };

  it('Point 18 (through real Session install): a hanging setFirmware (another tab holding IDB) never stalls setup', async () => {
    const idb1 = installFakeIdb(); restoreIdb = idb1.restore;
    const store1 = new BackupStore('gen2-point18-hang-db');
    const setFwHang = vi.spyOn(store1, 'setFirmware').mockImplementation(() => new Promise(() => {}));
    const panel1 = await fakeGen2({ layout: SIM_LAYOUT });
    const h1 = makeGen2Harness(panel1, store1, { adbPanel, knownAdbCount: adbCounts(0, 1) });
    await h1.session.connectFel();
    await vi.waitFor(() => expect(h1.session.store.state.setup.phase).toBe('settings'), { timeout: 5_000 });
    expect(setFwHang).toHaveBeenCalledTimes(1);
    expect(setFwHang).toHaveBeenCalledWith(expect.stringMatching(/^sonoff-gen2-backup-/), '4.7.0');
    h1.session.close();
  });

  it('Point 18 (through real Session install): a rejecting setFirmware never fails the install', async () => {
    const idb2 = installFakeIdb(); restoreIdb = idb2.restore;
    const store2 = new BackupStore('gen2-point18-fail-db');
    const setFwFail = vi.spyOn(store2, 'setFirmware').mockRejectedValue(new DOMException('QuotaExceeded', 'QuotaExceededError'));
    const panel2 = await fakeGen2({ layout: SIM_LAYOUT });
    const h2 = makeGen2Harness(panel2, store2, { adbPanel, knownAdbCount: adbCounts(0, 1) });
    await h2.session.connectFel();
    await vi.waitFor(() => expect(h2.session.store.state.setup.phase).toBe('settings'), { timeout: 5_000 });
    expect(setFwFail).toHaveBeenCalledTimes(1);
    expect(h2.session.store.state.screen).toBe('setup');
    h2.session.close();
  });

  it('Point 19a (through real Session install): two permitted adb devices skip recording firmware', async () => {
    const idb3 = installFakeIdb(); restoreIdb = idb3.restore;
    const store3 = new BackupStore('gen2-point19a-multi-db');
    const setFwSkip = vi.spyOn(store3, 'setFirmware');
    const panel3 = await fakeGen2({ layout: SIM_LAYOUT });
    const h3 = makeGen2Harness(panel3, store3, { adbPanel, knownAdbCount: adbCounts(0, 2) });
    h3.session.asks.open = (_, action) => action(); // Kiln can't tell which of the two it is: the person picks
    await h3.session.connectFel();
    await vi.waitFor(() => expect(h3.session.store.state.setup.phase).toBe('settings'), { timeout: 5_000 });
    expect(setFwSkip).not.toHaveBeenCalled();
    expect((await store3.original())?.firmware).toBeUndefined();
    h3.session.close();
  });

  it('skips recording firmware when the one permitted adb device is another panel, seen while this one still restarted', async () => {
    const idb4 = installFakeIdb(); restoreIdb = idb4.restore;
    const store4 = new BackupStore('gen2-other-panel-db');
    const setFwOther = vi.spyOn(store4, 'setFirmware');
    const panel4 = await fakeGen2({ layout: SIM_LAYOUT });
    const h4 = makeGen2Harness(panel4, store4, { adbPanel, knownAdbCount: adbCounts(1, 1) });
    h4.session.asks.open = (_, action) => action();
    await h4.session.connectFel();
    await vi.waitFor(() => expect(h4.session.store.state.setup.phase).toBe('settings'), { timeout: 5_000 });
    expect(setFwOther).not.toHaveBeenCalled();
    expect((await store4.original())?.firmware).toBeUndefined();
    h4.session.close();
  });

  it('DeepSeek check: multi-backup refused path with REAL isMagiskPatched on a really patched boot image skips it and selects the older stock backup', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('gen2-real-patched-db');
    const panel = await fakeGen2({ layout: SIM_LAYOUT });
    const stockBoot = new Uint8Array(panel.part('boot'));
    const stockUbootA = new Uint8Array(panel.copyA());
    expect(await isMagiskPatched(stockBoot)).toBe(false);
    expect(await isMagiskPatched(patchedBoot)).toBe(true);

    const stockRec = await saveGen2Backup(store, 'sonoff-gen2-backup-20261110-090000', '2026-11-10T09:00:00Z', {
      boot: stockBoot,
      uboot_a: stockUbootA,
    }, false);
    // Simulate a legacy/mislabeled record whose metadata says bootWasPatched: false even though its real boot IS patched
    const mislabeledPatched = await saveGen2Backup(store, 'sonoff-gen2-backup-20261220-164500', '2026-12-20T16:45:00Z', {
      boot: patchedBoot,
      uboot_a: stockUbootA,
    }, false);

    const { session } = makeGen2Harness(panel, store);
    await session.openUndo();
    expect(session.store.state.undo.selectedId).toBe(stockRec.meta.id);
    expect(session.store.state.undo.ready).toBe(true);
    expect(session.store.state.undo.browserBackups?.find((o) => o.id === mislabeledPatched.meta.id)?.problem).toBe('refused');
    expect(session.store.state.undo.fallbackNote).toContain("can't be used for Undo");
    session.close();
  });

  it('Point 8 & DeepSeek check: firmwareProps order and fallback on real frames (X1i/X2i use ro.build.version.incremental first)', async () => {
    expect(x1iFrame.firmwareProps).toEqual(['ro.build.version.incremental', 'ro.product.version']);
    expect(x2iFrame.firmwareProps).toEqual(['ro.build.version.incremental', 'ro.product.version']);
    expect(gen2Frame.firmwareProps).toEqual(['ro.build.display.id', 'ro.product.version']);
    expect(panel120Frame.firmwareProps).toEqual(['ro.product.version']);
    expect(dahuaFrame.firmwareProps).toEqual(['ro.product.lamy.version', 'ro.build.version.incremental']);

    const makePanel = (props: Record<string, string>) => ({
      run: async (cmd: string) => ({ out: `${props[cmd.replace(/^getprop /, '')] ?? ''}\n`, code: 0 }),
    });
    // X1i prefers incremental over static ro.product.version, and falls back cleanly
    expect(await readFirmwareVersion(
      makePanel({ 'ro.build.version.incremental': 'vCally.8f774e3', 'ro.product.version': 'shelly_x1i_1.0.0', 'ro.build.display.id': 'fallback' }),
      x1iFrame.firmwareProps,
    )).toBe('vCally.8f774e3');
    expect(await readFirmwareVersion(
      makePanel({ 'ro.product.version': 'shelly_x1i_1.0.0', 'ro.build.display.id': 'fallback' }),
      x1iFrame.firmwareProps,
    )).toBe('shelly_x1i_1.0.0');
    expect(await readFirmwareVersion(
      makePanel({ 'ro.build.display.id': 'fallback' }),
      x1iFrame.firmwareProps,
    )).toBe('fallback');
  });
});
