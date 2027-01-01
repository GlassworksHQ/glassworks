// The NSPanel Pro 120 for Kiln's wizard, over its RockUSB Loader (installer.json `transport` `rockusb`):
//
// 1. Connect (the UBOOT pad bridged to GND while plugging the internal micro-USB in, case open): the chip, the GPT and
//    both U-Boot copies are read and checked before anything is written. Copy A must be stock (equal to Copy B) or
//    Kiln's own temporary loader. Copy B is verified structurally (unsigned legacy `LOADER  `, valid seal, exact
//    read-guard and BOOT_LOADER patterns) before anything is written.
// 2. Unlock: the temporary loader (the 32 MiB read wall lifted, Loader again on every reset, as on the Wall Display
//    XL) goes into Copy A only, the changed sectors written; Copy A is read back whole and Copy B, never written, is
//    read back stock. Then a reset, which comes back to Loader by itself; the UBOOT pad stays the fallback
//    (research/hardware.md, "Loader again after a reset").
// 3. Install, in the temporary loader: the backup (GPT, the stock loader, Copy A, boot whole, recovery whole, misc;
//    boot read twice), the boot patch (Magisk for arm64 on the v0 header, the RSCE `logo.bmp` splash, the frame-agent
//    overlay, the boot animation), boot written whole and read back whole, then Copy A put back to stock and read back
//    with Copy B, and a reset into Android. `vbmeta` is never written: stock 3.7.0 has no vbmeta partition and no
//    dm-verity/AVB request (research/hardware.md, "the whole eMMC, read offline").
// 4. Provisioning over adb (provision.ts), after the image's baked adb key authenticates this browser.
import { bootKernelLine, compareBootImages, isMagiskPatched, isWholeBootImage, magiskBusybox, patchBoot, replaceBootRsceEntries, type PatchInput, type PatchResult } from '@glassworks/bootpatch';
import {
  BackupRefused, copyAName, type AppResult, type InstallerLink, type LoaderDevice, type MakeLoader, type PatchContext, type Recipe,
} from '@glassworks/kiln-core';
import type { RockUsbLoader, RockUsbLayout } from '@glassworks/kiln-core';
import { readUndoBackup } from './backup';
import { LAYOUT } from './stock';
import { nspanelOverlay } from './overlay';
import { provision, type ProvisionOptions } from './provision';
import { loaderFrom, isTemporaryLoader } from './uboot';

/** The blobs the install takes (kiln/assets.lock.json once the frame's root side is staged). `ns-apk`: Glassworks. */
export type AssetName =
  | 'magisk' | 'ns-rc' | 'ns-frame-sh' | 'ns-agent-sh' | 'ns-radio-sh' | 'ns-serial-bridge' | 'loader-sh' | 'agent-lib-sh' | 'update-sh' | 'ns-firstboot-sh'
  | 'ns-modes-sh' | 'ns-radio-tool' | 'ns-otbr-agent' | 'ns-ot-ctl' | 'ns-rcp' | 'ns-router'
  | 'xl-verify' | 'bundle-keys'
  | 'ns-rro-hotspot-name'
  | 'ns-bootanimation' | 'ns-splash'
  | 'ns-apk';

export type SetUpOptions = Omit<ProvisionOptions, 'apk'>;

/** What a test or the simulated device swaps for the real thing. Every default is the real install's. */
export interface NspanelRecipeOptions {
  layout?: RockUsbLayout;
  /** Optional stock U-Boot header SHA-256 hash(es) to require in addition to structural verification; default `null` (matches Shelly XL). */
  loaderPin?: string | readonly string[] | null;
  /** bootpatch's Magisk patch, by default. */
  patch?: (input: PatchInput) => Promise<PatchResult>;
  /** Magisk's arm64 busybox out of its APK, by default. */
  busybox?: (magiskApk: Uint8Array) => Promise<Uint8Array>;
  isPatched?: (boot: Uint8Array) => Promise<boolean>;
  /** The RSCE splash replacement, by default `logo.bmp` alone (this container has no `logo_kernel.bmp`). */
  splash?: (boot: Uint8Array, bmp: Uint8Array) => Promise<Uint8Array>;
}

/** The connect step's device, as the recipe takes it: a RockUSB Loader. */
type Loader = RockUsbLoader & LoaderDevice;

/** This container's early splash is `logo.bmp` only; the rest of the RSCE (battery images, the DTB) stays as it is. */
const replaceSplash = (boot: Uint8Array, bmp: Uint8Array) => replaceBootRsceEntries(boot, { 'logo.bmp': bmp });

export function nspanelRecipe(o: NspanelRecipeOptions = {}): Recipe<AssetName, SetUpOptions, AppResult, Loader> {
  const layout = o.layout ?? LAYOUT;
  const copyA = copyAName(layout);
  const make: MakeLoader = loaderFrom(o.loaderPin ?? null);
  const isPatched = o.isPatched ?? ((boot: Uint8Array) => isMagiskPatched(boot, 0));
  return {
    fel: {
      async checkChip(dev) {
        const f = await dev.read(layout, make);
        const a = f.state === 'stock' ? 'stock' : f.state === 'temporary' ? 'already Kiln\'s temporary loader' : 'partly Kiln\'s temporary loader (a run stopped there)';
        return `chip ${f.chip}; GPT read (${f.gpt.partitions.length} partitions), layout OK; ${layout.loader.part}: Copy A ${a}, Copy B stock`;
      },
      async checkpoint(dev) {
        const found = dev.found;
        const size = layout.loader.copyBytes;
        if (!found || found.copyA.length !== size || found.stock.length !== size)
          throw new BackupRefused('Incomplete loader read. Nothing was written.');
        // Preserve the actual bytes, including an interrupted prior run. The later Undo backup holds stock.
        const data = new Uint8Array(2 * size);
        data.set(found.copyA);
        data.set(found.stock, size);
        return { part: layout.loader.part, data };
      },
      // unlock uses only the stock loader read from the device (Copy B), so undo needs no network downloads
      loader: [],
      installAssets: ['magisk', 'ns-rc', 'ns-frame-sh', 'ns-agent-sh', 'ns-radio-sh', 'ns-serial-bridge',
        'ns-modes-sh', 'ns-radio-tool', 'ns-otbr-agent', 'ns-ot-ctl', 'ns-rcp', 'ns-router',
        'loader-sh', 'agent-lib-sh', 'update-sh', 'ns-firstboot-sh', 'xl-verify', 'bundle-keys', 'ns-apk'],
      // without it the setup hotspot keeps Android's AndroidShare_NNNN, as on stock
      optionalInstallAssets: ['ns-rro-hotspot-name'],
      brandingAssets: ['ns-bootanimation', 'ns-splash'],
      boot: (dev, _loader, onProgress) => dev.unlock(layout, onProgress),
      writes: { title: 'Opening the panel to Kiln', sub: `Writing a temporary loader to ${layout.loader.part} Copy A · Copy B stays as it is` },
      // Copy A restarts back into the same RockUSB Loader (2207:330d); give WebUSB auto-reconnect 15 s to pick it up
      // silently before asking (installer.json `asks.fastboot`, which keeps the UBOOT pad as the fallback).
      reconnectAskAfterMs: 15_000,
    },

    async checkLayout(link) {
      for (const [name, want] of Object.entries(layout.parts)) {
        const size = await link.partitionSize(name);
        const wantBytes = want.sectors * 512;
        if (want.minSectors ? size < wantBytes : size !== wantBytes) {
          const exp = want.minSectors ? `at least ${wantBytes}` : `${wantBytes}`;
          throw new Error(`${name} is ${size} bytes, not ${exp}. Nothing was changed.`);
        }
      }
      return 'partition sizes OK (NSPanel Pro 120)';
    },

    backup: {
      // gpt, the stock loader (both copies) and misc for the record; Copy A, boot and recovery whole. Undo puts back
      // boot, then Copy A. Never keypart, STSN, stback, smatek, security or frp: those are unit-unique.
      parts: ['gpt', layout.loader.part, copyA, 'boot', 'recovery', 'misc'],
      restore: ['boot', copyA],
      readUndoBackup: (zip, knownPrefixes) => readUndoBackup(zip, layout, knownPrefixes),
      idPrefix: 'nspanel-pro-120-backup',
      db: 'nspanel-pro-120-backups',
      isPatched,
      compareBoot: compareBootImages,
      kernelLine: bootKernelLine,
      // Known limit: stock NSPanel Pro 120 boots do not carry a full standard header `id`. If a first Install stops
      // after the temporary loader went in and a later try stops early, the temporary loader stays and the screen
      // stays dark until an install or restore finishes (safe side; never use "matches a saved backup" as extra proof,
      // because a backup can be taken from a half-written boot).
      isWholeBoot: isWholeBootImage,
      ours: { [copyA]: { what: 'loader', is: isTemporaryLoader } },
      async checkUndo(fb, files) {
        const want = files.get(copyA);
        const stock = await fb.readPartition(copyA);
        if (!want || want.length !== stock.length || !want.every((b, i) => b === stock[i])) {
          throw new BackupRefused('that loader copy is not the stock loader this device holds in Copy B. Nothing was written.');
        }
      },
    },

    patching: 'Adding root, the frame agent and Glassworks\' boot screens',

    async patchBoot(ctx: PatchContext<AssetName>) {
      const { backup, asset, branding, log } = ctx;
      const has = async (n: AssetName) => (await ctx.hasAsset?.(n)) ?? false;
      const [magiskApk, rc, frameSh, agentSh, radioSh, serialBridge, loaderSh, agentLibSh, updateSh, firstbootSh, verify, bundleKeys] = await Promise.all([
        asset('magisk'), asset('ns-rc'), asset('ns-frame-sh'), asset('ns-agent-sh'), asset('ns-radio-sh'), asset('ns-serial-bridge'),
        asset('loader-sh'), asset('agent-lib-sh'), asset('update-sh'), asset('ns-firstboot-sh'), asset('xl-verify'), asset('bundle-keys'),
      ]);
      const [modesSh, radioTool, otbrAgent, otCtl, rcp, router] = await Promise.all([
        asset('ns-modes-sh'), asset('ns-radio-tool'), asset('ns-otbr-agent'), asset('ns-ot-ctl'), asset('ns-rcp'), asset('ns-router'),
      ]);
      const overlay = nspanelOverlay({
        modesSh, radioTool, otbrAgent, otCtl, rcp, router,
        rc, frameSh, agentSh, radioSh, serialBridge, loaderSh, agentLibSh, updateSh, firstbootSh, verify, bundleKeys,
        magiskBusybox: await (o.busybox ?? ((apk) => magiskBusybox(apk, 'arm64-v8a')))(magiskApk),
        adbKeys: ctx.adbPublicKey ? new TextEncoder().encode(`${ctx.adbPublicKey}\n`) : undefined,
        bootAnimation: branding && (await has('ns-bootanimation')) ? await asset('ns-bootanimation') : undefined,
        hotspotName: (await has('ns-rro-hotspot-name')) ? await asset('ns-rro-hotspot-name') : undefined,
      });
      let boot = backup.get('boot')!;
      if (branding && (await has('ns-splash'))) {
        boot = await (o.splash ?? replaceSplash)(boot, await asset('ns-splash'));
        log('splash: logo.bmp replaced in the boot image\'s RSCE resources');
      }
      // v0 header, arm64 ramdisk, no preinit device: stock boot carries the kernel and the RSCE second stage, and this
      // Android 8.1 ramdisk is single-stage (research/hardware.md, "offline boot test").
      const patched = await (o.patch ?? patchBoot)({ boot, magiskApk, overlay, abi: 'arm64-v8a', headerVersion: 0 });
      patched.log.forEach((l) => log(l));
      return patched.image;
    },

    writesBeforeBoot: async () => [],

    // the stock loader back in Copy A, from the backup this run just stored (a link refuses anything but Copy B's bytes)
    writesAfterBoot: async ({ backup }) => [{ part: copyA, data: backup.get(copyA)!, what: 'Putting the stock loader back' }],

    // when backup or patch stops before touching boot, put Copy A back from Copy B right away so the panel boots stock Android
    async restoreLoader(fb: InstallerLink, log) {
      const stock = await fb.readPartition(copyA);
      await fb.flashVerified(copyA, stock);
      log(`${copyA} restored to stock and verified`);
      await fb.reboot();
      log('restarting into the panel\'s original software');
    },

    async setUp(panel, opts, { asset, step }) {
      return provision(panel, { ...opts, onStep: opts.onStep ?? step, apk: await asset('ns-apk') });
    },
  };
}

/** The real install. */
export const nspanel = nspanelRecipe();
