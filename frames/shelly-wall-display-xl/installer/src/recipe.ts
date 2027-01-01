// The Shelly Wall Display XL for Kiln's wizard, over its RockUSB Loader (installer.json `transport` `rockusb`):
//
// 1. Connect (the top bezel button held while plugging in USB-C): the chip, the GPT and the whole loader partition are
//    read and checked before anything is written. Copy A must be stock (equal to Copy B) or Kiln's own temporary loader.
// 2. Unlock: the temporary loader (the 32 MiB read wall lifted, Loader again on every reset) goes into Copy A only, the
//    changed sectors written; Copy A is read back whole and Copy B, never written, is read back stock. Then a reset.
// 3. Install, in the temporary loader: the backup (GPT, the stock loader, Copy A, boot whole, recovery whole; boot read
//    twice), the boot patch (Magisk for arm64 with its preinit on cache, the RSCE splash, the overlay), boot written
//    whole and read back whole, then Copy A put back to stock and read back with Copy B, and a reset into Android.
//    vbmeta is never written: the stock vbmeta already doesn't enforce verification (research/hardware.md).
// 4. Provisioning over adb (provision.ts).
import { bootKernelLine, compareBootImages, isMagiskPatched, isWholeBootImage, magiskBusybox, patchBoot, replaceBootRsceLogos, type PatchInput, type PatchResult } from '@glassworks/bootpatch';
import {
  BackupRefused, RockUsbLoader, copyAName,
  type AppResult, type LoaderDevice, type MakeLoader, type PatchContext, type Recipe, type RockUsbLayout,
} from '@glassworks/kiln-core';
import { patchUbootReadLimit } from '@glassworks/rockusb';
import { XL_LAYOUT } from './layout';
import { XL_RROS, xlOverlay } from './overlay';
import { provision, type ProvisionOptions } from './provision';

/** The blobs the install takes (kiln/assets.lock.json once the frame's root side is staged). `xl-apk`: Glassworks. */
export type AssetName =
  | 'magisk' | 'xl-rc' | 'xl-frame-sh' | 'loader-sh' | 'agent-lib-sh' | 'xl-agent-sh' | 'update-sh' | 'firstboot-sh'
  | 'xl-verify' | 'bundle-keys'
  | 'xl-bootanimation' | 'xl-splash'
  | 'xl-rro-hotspot-name' | 'xl-rro-boot-strings' | 'xl-apk';

export type SetUpOptions = Omit<ProvisionOptions, 'apk'>;

/** The temporary loader: Copy A with the read wall lifted and Loader on every reset (rockusb fit.ts). */
export const temporaryLoader: MakeLoader = async (stock) => (await patchUbootReadLimit(stock, { autoLoader: true })).patched;

/** Whether a loader copy is already Kiln's temporary one: its read guard is gone, so the patch finds none to flip. */
export async function isTemporaryLoader(copy: Uint8Array): Promise<boolean> {
  try { await patchUbootReadLimit(copy); return false; } catch (e) { return /found 0/.test((e as Error).message); }
}

/** What a test or the simulated device swaps for the real thing. Every default is the real install's. */
export interface XlRecipeOptions {
  layout?: RockUsbLayout;
  /** bootpatch's Magisk patch, by default. */
  patch?: (input: PatchInput) => Promise<PatchResult>;
  /** Magisk's arm64 busybox out of its APK, by default. */
  busybox?: (magiskApk: Uint8Array) => Promise<Uint8Array>;
  isPatched?: (boot: Uint8Array) => Promise<boolean>;
  splash?: (boot: Uint8Array, bmp: Uint8Array) => Promise<Uint8Array>;
}

/** The connect step's device, as the recipe takes it: a RockUSB Loader. */
type Loader = RockUsbLoader & LoaderDevice;

export function xlRecipe(o: XlRecipeOptions = {}): Recipe<AssetName, SetUpOptions, AppResult, Loader> {
  const layout = o.layout ?? XL_LAYOUT;
  const copyA = copyAName(layout);
  const isPatched = o.isPatched ?? isMagiskPatched;
  return {
    fel: {
      async checkChip(dev) {
        const f = await dev.read(layout, temporaryLoader);
        const a = f.state === 'stock' ? 'stock' : f.state === 'temporary' ? 'already Kiln\'s temporary loader' : 'partly Kiln\'s temporary loader (a run stopped there)';
        return `chip ${f.chip}; GPT read (${f.gpt.partitions.length} partitions), layout OK; ${layout.loader.part}: Copy A ${a}, Copy B stock`;
      },
      // unlock uses only the stock loader read from the device (Copy B), so undo needs no network downloads;
      // install assets and staged branding assets are prefetched and verified before the first write on install only
      loader: [],
      installAssets: ['magisk', 'xl-rc', 'xl-frame-sh', 'loader-sh', 'agent-lib-sh', 'xl-agent-sh', 'update-sh', 'firstboot-sh', 'xl-verify', 'bundle-keys'],
      optionalInstallAssets: XL_RROS.map((n) => `xl-rro-${n}` as const),
      brandingAssets: ['xl-bootanimation', 'xl-splash'],
      async checkpoint(dev) {
        const f = dev.found ?? await dev.read(layout, temporaryLoader);
        return { part: copyA, data: f.stock };
      },
      boot: (dev, _loader, onProgress) => dev.unlock(layout, onProgress),
      writes: { title: 'Opening the panel to Kiln', sub: `Writing a temporary loader to ${layout.loader.part} Copy A · Copy B stays as it is` },
      // Copy A restarts back into the same RockUSB Loader VID:PID (2207:350a) in ~5–6 s; give WebUSB auto-reconnect
      // time to pick it up silently instead of flashing the picker at 4 s.
      reconnectAskAfterMs: 15_000,
    },

    async checkLayout(link) {
      for (const [name, want] of Object.entries(layout.parts)) {
        const size = await link.partitionSize(name);
        if (size !== want.sectors * 512) throw new Error(`${name} is ${size} bytes, not ${want.sectors * 512}. Nothing was changed.`);
      }
      return 'partition sizes OK (Wall Display XL)';
    },

    backup: {
      // gpt, the stock loader, and misc for the record; Copy A, boot and recovery whole. Undo puts back boot, then Copy A.
      parts: ['gpt', layout.loader.part, copyA, 'boot', 'recovery', 'misc'],
      restore: ['boot', copyA],
      idPrefix: 'shelly-xl-backup',
      db: 'shelly-xl-backups',
      isPatched,
      compareBoot: compareBootImages,
      kernelLine: bootKernelLine,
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
      const [magiskApk, rc, frameSh, loaderSh, agentLibSh, agentSh, updateSh, firstbootSh, verify, bundleKeys] = await Promise.all([
        asset('magisk'), asset('xl-rc'), asset('xl-frame-sh'), asset('loader-sh'), asset('agent-lib-sh'), asset('xl-agent-sh'), asset('update-sh'), asset('firstboot-sh'), asset('xl-verify'), asset('bundle-keys'),
      ]);
      const rros: Partial<Record<(typeof XL_RROS)[number], Uint8Array>> = {};
      for (const name of XL_RROS) if (await has(`xl-rro-${name}`)) rros[name] = await asset(`xl-rro-${name}`);
      const overlay = xlOverlay({
        rc, frameSh, loaderSh, agentLibSh, agentSh, updateSh, firstbootSh, verify, bundleKeys, rros,
        magiskBusybox: await (o.busybox ?? ((apk) => magiskBusybox(apk, 'arm64-v8a')))(magiskApk),
        adbKeys: ctx.adbPublicKey ? new TextEncoder().encode(`${ctx.adbPublicKey}\n`) : undefined,
        bootAnimation: branding && (await has('xl-bootanimation')) ? await asset('xl-bootanimation') : undefined,
      });
      let boot = backup.get('boot')!;
      if (branding && (await has('xl-splash'))) {
        boot = await (o.splash ?? replaceBootRsceLogos)(boot, await asset('xl-splash'));
        log('splash: logo.bmp and logo_kernel.bmp replaced in the boot image\'s resources');
      }
      const patched = await (o.patch ?? patchBoot)({ boot, magiskApk, overlay, abi: 'arm64-v8a', preinitDevice: 'cache' });
      patched.log.forEach((l) => log(l));
      return patched.image;
    },

    // vbmeta stays: the stock one doesn't enforce verification
    writesBeforeBoot: async () => [],

    // the stock loader back in Copy A, from the backup this run just stored (a link refuses anything but Copy B's bytes)
    writesAfterBoot: async ({ backup }) => [{ part: copyA, data: backup.get(copyA)!, what: 'Putting the stock loader back' }],

    // when backup or patch stops before touching boot, put Copy A back from Copy B right away so the panel boots stock Android
    async restoreLoader(fb, log) {
      const stock = await fb.readPartition(copyA);
      await fb.flashVerified(copyA, stock);
      log(`${copyA} restored to stock and verified`);
      await fb.reboot();
      log('restarting into the panel\'s original software');
    },

    async setUp(panel, opts, { asset, step }) {
      return provision(panel, { ...opts, apk: await asset('xl-apk') }, step);
    },
  };
}

/** The real install. */
export const shellyXl = xlRecipe();
