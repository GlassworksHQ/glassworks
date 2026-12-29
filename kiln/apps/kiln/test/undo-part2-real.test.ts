// Real-engine Part 2 test (node environment, real Gen 2 RockUSB loader + put-back):
// Point 22: after giveBack sets inRecovery: true, a recovery boot mismatch puts the stock loader back
// (LOADER_PUT_BACK) and clears inRecovery to false so the panel is back in Android and Connect doesn't
// falsely claim it's restarting into recovery on its own.
import { afterEach, describe, expect, it } from 'vitest';
import { patchBootImage, type MagiskBinaries, type PatchInput } from '@glassworks/bootpatch';
import { elf, pattern } from '@glassworks/bootpatch/synth';
import {
  BackupStore, LOADER_PUT_BACK, RockUsbInstaller, RockUsbLoader, backupFile, type BackupMeta,
} from '@glassworks/kiln-core';
import { RockUsbDevice } from '@glassworks/rockusb';
import { SIM_LAYOUT, gen2Recipe, temporaryLoader } from '@glassworks/sonoff-nspanel-pro-gen2-installer';
import { ARM64_BUSYBOX, ROOT_FILES, fakeGen2 } from '@glassworks/sonoff-nspanel-pro-gen2-installer/fakes';
import { kilnFrame as gen2Frame } from '@glassworks/sonoff-nspanel-pro-gen2-installer/kiln';
import { installFakeIdb } from '../../../packages/kiln-core/test/fakeIdb';
import { Session } from '../src/wizard/session';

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

describe('Point 22 (real Gen 2 recipe with loader write and put-back)', () => {
  it('clears inRecovery when LOADER_PUT_BACK runs after a boot mismatch, while keeping appsBack true', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('gen2-point22-db');
    const panel = await fakeGen2({ layout: SIM_LAYOUT });
    const stockBoot = new Uint8Array(panel.part('boot'));
    const stockUbootA = new Uint8Array(panel.copyA());

    // Build a stock backup with a DIFFERENT kernel byte so Copy B passes but compareBoot stops!
    const otherKernelBoot = new Uint8Array(stockBoot);
    otherKernelBoot[2048 + 64]! ^= 0xff;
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
    await new RockUsbDevice(panel.device).writeLba(SIM_LAYOUT.parts.boot!.startLba, patchedBoot);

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
    // Point 22: LOADER_PUT_BACK cleared inRecovery (panel is back in Android), while appsBack stays true!
    expect(session.store.state.undo.inRecovery).toBe(false);
    expect(session.store.state.undo.appsBack).toBe(true);
    session.close();
  });
});
