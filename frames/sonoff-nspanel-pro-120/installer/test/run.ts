// The tests' install and undo: kiln-core's InstallFlow (the engine the wizard runs) with this frame's recipe, over a
// simulated panel (fakes.ts) whose USB is watched, so a test can say which sectors were written, when, and in what
// order with the backup. The boot patch is bootpatch's own, with made-up Magisk binaries in place of the APK's.
import type { AdbKey } from '@glassworks/adb';
import { patchBootImage } from '@glassworks/bootpatch';
import {
  InstallFlow, RockUsbInstaller, RockUsbLoader, restoreFromBackup,
  type BackupFile, type BackupMeta, type FlowUi, type InstallerLink, type Progress,
} from '@glassworks/kiln-core';
import { Opcode, type RockUsbTransport } from '@glassworks/rockusb';
import { loaderFrom } from '../src/uboot';
import { nspanelRecipe, type AssetName, type NspanelRecipeOptions } from '../src/recipe';
import { SimPanel, ARM64_BUSYBOX, ARM64_MAGISK, HOTSPOT_NAME_APK, ROOT_FILES, testApk, type FakeNspanel } from './fakes';

export interface UsbEvent { kind: 'write' | 'read' | 'reset'; lba: number; sectors: number }

/** The panel's USB with every command logged: writes and reads by LBA, and resets. */
export function watched(x: FakeNspanel, log: UsbEvent[], o: { failWriteAt?: number } = {}): RockUsbTransport {
  let writes = 0;
  let csw: 'fail' | undefined;
  return {
    async bulkOut(data) {
      if (data.length === 31 && data[0] === 0x55 && data[1] === 0x53 && data[2] === 0x42 && data[3] === 0x43) {
        const op = data[15]!;
        const v = new DataView(data.buffer, data.byteOffset + 15);
        if (op === Opcode.WriteLba || op === Opcode.ReadLba) {
          log.push({ kind: op === Opcode.WriteLba ? 'write' : 'read', lba: v.getUint32(2, false), sectors: v.getUint16(7, false) });
          if (op === Opcode.WriteLba && o.failWriteAt !== undefined && writes++ === o.failWriteAt) csw = 'fail';
        }
        if (op === Opcode.ResetDevice) log.push({ kind: 'reset', lba: 0, sectors: 0 });
      }
      await x.device.bulkOut(data);
    },
    async bulkIn(n) {
      const got = await x.device.bulkIn(n);
      // the write's data landed, then the cable went before its status came back
      if (n === 13 && csw === 'fail') { csw = undefined; throw new Error('transferIn: the device was disconnected'); }
      return got;
    },
    close: async () => {},
  };
}

export const ASSETS: Partial<Record<AssetName, Uint8Array>> = {
  magisk: new TextEncoder().encode('a made-up Magisk APK'),
  'ns-rc': ROOT_FILES.rc,
  'ns-frame-sh': ROOT_FILES.frameSh,
  'ns-agent-sh': ROOT_FILES.agentSh,
  'ns-radio-sh': ROOT_FILES.radioSh,
  'ns-serial-bridge': ROOT_FILES.serialBridge,
  'ns-modes-sh': ROOT_FILES.modesSh,
  'ns-radio-tool': ROOT_FILES.radioTool,
  'ns-otbr-agent': ROOT_FILES.otbrAgent,
  'ns-ot-ctl': ROOT_FILES.otCtl,
  'ns-rcp': ROOT_FILES.rcp,
  'ns-router': ROOT_FILES.router,
  'loader-sh': ROOT_FILES.loaderSh,
  'agent-lib-sh': ROOT_FILES.agentLibSh,
  'update-sh': ROOT_FILES.updateSh,
  'ns-firstboot-sh': ROOT_FILES.firstbootSh,
  'xl-verify': ROOT_FILES.verify,
  'bundle-keys': ROOT_FILES.bundleKeys,
  'ns-rro-hotspot-name': HOTSPOT_NAME_APK,
  'ns-apk': testApk(),
};

export interface Patched { abi?: string; preinitDevice?: string; headerVersion?: 0 | 1 | 2; overlay: string[] }

/** The recipe a test runs: the real one, with the simulated layout and bootpatch's patch over made-up Magisk binaries. */
export function testRecipe(x: FakeNspanel, patched: Patched[] = [], o: NspanelRecipeOptions = {}) {
  return nspanelRecipe({
    layout: x.layout,
    loaderPin: null,
    busybox: async () => ARM64_BUSYBOX,
    patch: async (i) => {
      patched.push({ abi: i.abi, preinitDevice: i.preinitDevice, headerVersion: i.headerVersion, overlay: i.overlay.map((f) => f.path) });
      return patchBootImage({ boot: i.boot, headerVersion: i.headerVersion, magisk: ARM64_MAGISK, overlay: i.overlay, preinitDevice: i.preinitDevice });
    },
    ...o,
  });
}

export interface Run {
  usb: UsbEvent[];
  logs: string[];
  progress: Progress[];
  saved: { meta: BackupMeta; files: BackupFile[] }[];
  /** USB events before the backup was stored. */
  beforeSave?: number;
  checkpoint?: { meta: BackupMeta; files: BackupFile[]; verifiedAt?: number };
  patched: Patched[];
  android: SimPanel;
}

export function world(x: FakeNspanel, o: { failWriteAt?: number; assets?: Partial<Record<AssetName, Uint8Array>> } = {}) {
  const r: Run = { usb: [], logs: [], progress: [], saved: [], patched: [], android: x.android };
  const assets = o.assets ?? ASSETS;
  const transport = watched(x, r.usb, o);
  const ui: FlowUi = { log: (l) => r.logs.push(l), progress: (p) => r.progress.push(p), partition: () => {}, ask: (_k, action) => action() };
  const link = async () => RockUsbInstaller.open(transport, x.layout, loaderFrom(null));
  const deps = {
    asset: async (n: AssetName) => { const b = assets[n]; if (!b) throw new Error(`no ${n}`); return b; },
    hasAsset: async (n: AssetName) => !!assets[n],
    backups: {
      save: async (meta: BackupMeta, files: BackupFile[]) => {
        if (meta.checkpoint) r.checkpoint = structuredClone({ meta, files });
        else { r.beforeSave = r.usb.length; r.saved.push({ meta, files }); }
      },
      files: async (meta: BackupMeta) => {
        if (r.checkpoint?.meta.id === meta.id) {
          r.checkpoint.verifiedAt = r.usb.length;
          return r.checkpoint.files;
        }
        const hit = r.saved.find((s) => s.meta.id === meta.id);
        if (!hit) throw new Error('missing backup');
        return hit.files;
      },
      original: async () => [...r.saved].reverse().find((s) => !s.meta.bootWasPatched)?.meta,
    },
    key: { publicKey: 'QAAAAtest kiln@test' } as AdbKey,
    devices: {
      knownFastboot: async () => (x.device.unlocked ? link() : undefined),
      requestFastboot: link,
      knownAdb: async () => r.android,
      requestAdb: async () => r.android,
    },
    sleep: async () => {},
  };
  return { r, transport, ui, deps, loader: () => new RockUsbLoader(transport) };
}

/** The whole install, as the wizard runs it: connect and unlock, the install, Android, the app. */
export async function install(x: FakeNspanel, o: { failWriteAt?: number; recipe?: ReturnType<typeof testRecipe>; branding?: boolean } = {}) {
  const w = world(x, o);
  const recipe = o.recipe ?? testRecipe(x, w.r.patched);
  const flow = new InstallFlow(recipe, { ...w.deps, branding: o.branding ?? false }, w.ui);
  await flow.bootFromFel(w.loader());
  const link = await flow.connectFastboot();
  const result = await flow.install(link);
  const panel = await flow.connectAdb();
  await flow.setUpApp(panel, {});
  return { ...w, result };
}

/** Undo with a backup's files, as the wizard runs it: connect and unlock, then boot and Copy A back from the backup. */
export async function undo(x: FakeNspanel, files: Map<string, Uint8Array>, o: { assets?: Partial<Record<AssetName, Uint8Array>>; wipe?: string } = {}) {
  const w = world(x, o);
  const recipe = testRecipe(x, w.r.patched);
  const flow = new InstallFlow(recipe, w.deps, w.ui);
  await flow.bootFromFel(w.loader(), { forUndo: true });
  const link: InstallerLink = await flow.connectFastboot();
  await restoreFromBackup(recipe.backup, link, files, (l) => w.r.logs.push(l), undefined, recipe.restoreLoader, o.wipe);
  return w;
}
