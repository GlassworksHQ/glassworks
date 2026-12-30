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
import { temporaryLoader, xlRecipe, type AssetName, type XlRecipeOptions } from '../src/recipe';
import { ARM64_BUSYBOX, ARM64_MAGISK, FakeXlAndroid, ROOT_FILES, type FakeXl } from './fakes';

export interface UsbEvent { kind: 'write' | 'read' | 'reset'; lba: number; sectors: number }

/** The panel's USB with every command logged: writes and reads by LBA, and resets. */
export function watched(x: FakeXl, log: UsbEvent[], o: { failWriteAt?: number } = {}): RockUsbTransport {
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
  'xl-rc': ROOT_FILES.rc,
  'xl-frame-sh': ROOT_FILES.frameSh,
  'loader-sh': ROOT_FILES.loaderSh,
  'agent-lib-sh': ROOT_FILES.agentLibSh,
  'xl-agent-sh': ROOT_FILES.agentSh,
  'update-sh': ROOT_FILES.updateSh,
  'firstboot-sh': ROOT_FILES.firstbootSh,
  'xl-verify': ROOT_FILES.verify,
  'bundle-keys': ROOT_FILES.bundleKeys,
  'xl-apk': new TextEncoder().encode('a made-up Glassworks APK'),
};

export interface Patched { abi?: string; preinitDevice?: string; overlay: string[] }

/** The recipe a test runs: the real one, with the simulated layout and bootpatch's patch over made-up Magisk binaries. */
export function testRecipe(x: FakeXl, patched: Patched[] = [], o: XlRecipeOptions = {}) {
  return xlRecipe({
    layout: x.layout,
    busybox: async () => ARM64_BUSYBOX,
    patch: async (i) => {
      patched.push({ abi: i.abi, preinitDevice: i.preinitDevice, overlay: i.overlay.map((f) => f.path) });
      return patchBootImage({ boot: i.boot, magisk: ARM64_MAGISK, overlay: i.overlay, preinitDevice: i.preinitDevice });
    },
    ...o,
  });
}

export interface Run {
  usb: UsbEvent[];
  logs: string[];
  progress: Progress[];
  saved: { meta: BackupMeta; files: BackupFile[] }[];
  checkpoints: { meta: BackupMeta; files: BackupFile[]; usbCount: number }[];
  /** USB events before the backup was stored. */
  beforeSave?: number;
  patched: Patched[];
  android: FakeXlAndroid;
}

export function world(x: FakeXl, o: { failWriteAt?: number; assets?: Partial<Record<AssetName, Uint8Array>> } = {}) {
  const r: Run = { usb: [], logs: [], progress: [], saved: [], checkpoints: [], patched: [], android: new FakeXlAndroid() };
  const assets = o.assets ?? ASSETS;
  const transport = watched(x, r.usb, o);
  const ui: FlowUi = { log: (l) => r.logs.push(l), progress: (p) => r.progress.push(p), partition: () => {}, ask: (_k, action) => action() };
  const link = async () => RockUsbInstaller.open(transport, x.layout, temporaryLoader);
  const checkpoints = new Map<string, BackupFile[]>();
  const deps = {
    asset: async (n: AssetName) => { const b = assets[n]; if (!b) throw new Error(`no ${n}`); return b; },
    hasAsset: async (n: AssetName) => !!assets[n],
    backups: {
      save: async (meta: BackupMeta, files: BackupFile[]) => {
        if (meta.checkpoint) {
          checkpoints.set(meta.id, files);
          r.checkpoints.push({ meta, files, usbCount: r.usb.length });
          return;
        }
        r.beforeSave = r.usb.length;
        r.saved.push({ meta, files });
      },
      files: async (meta: BackupMeta) => checkpoints.get(meta.id) ?? r.saved.find((s) => s.meta.id === meta.id)?.files ?? [],
      list: async () => [...r.checkpoints.map((c) => c.meta), ...r.saved.map((s) => s.meta)],
      original: async () => r.saved.find((s) => !s.meta.bootWasPatched)?.meta,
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
export async function install(x: FakeXl, o: { failWriteAt?: number; recipe?: ReturnType<typeof testRecipe>; branding?: boolean } = {}) {
  const w = world(x, o);
  const recipe = o.recipe ?? testRecipe(x, w.r.patched);
  const flow = new InstallFlow(recipe, { ...w.deps, branding: o.branding ?? false }, w.ui);
  await flow.bootFromFel(w.loader());
  const link = await flow.connectFastboot();
  const result = await flow.install(link);
  const panel = await flow.connectAdb();
  await flow.setUpApp(panel, { clock24: true });
  return { ...w, result };
}

/** Undo with a backup's files, as the wizard runs it: connect and unlock, then boot and Copy A back from the backup. `wipe`: the factory depth's partition. */
export async function undo(x: FakeXl, files: Map<string, Uint8Array>, o: { assets?: Partial<Record<AssetName, Uint8Array>>; wipe?: string } = {}) {
  const w = world(x, o);
  const recipe = testRecipe(x, w.r.patched);
  const flow = new InstallFlow(recipe, w.deps, w.ui);
  await flow.bootFromFel(w.loader(), { forUndo: true });
  const link: InstallerLink = await flow.connectFastboot();
  await restoreFromBackup(recipe.backup, link, files, (l) => w.r.logs.push(l), undefined, recipe.restoreLoader, o.wipe);
  return w;
}
