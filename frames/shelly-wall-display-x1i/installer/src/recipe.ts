// The Shelly Wall Display X1i for Kiln's wizard, over its RockUSB Loader (legacy LOADER U-Boot + Android 11 boot v2).
import { bootSecond, compareBootImages, isMagiskPatched, isRsce, isWholeBootImage, magiskBusybox, patchBoot, readBootRsce, replaceBootRsceLogos, type PatchInput, type PatchResult } from '@glassworks/bootpatch';
import {
  BackupRefused, RockUsbLoader, copyAName,
  type AppResult, type LoaderDevice, type MakeLoader, type PatchContext, type Recipe, type RockUsbLayout,
} from '@glassworks/kiln-core';
import { inspectLoaderImage, patchLoaderReadLimit } from '@glassworks/rockusb';
import { X1I_LAYOUT } from './layout';
import { X1I_RROS, x1iOverlay } from './overlay';
import { provision, type ProvisionOptions } from './provision';

export type AssetName =
  | 'magisk' | 'x1i-rc' | 'x1i-frame-sh' | 'shelly-stargate-lib-sh'
  | 'loader-sh' | 'agent-lib-sh' | 'x1i-agent-sh' | 'update-sh' | 'firstboot-sh'
  | 'xl-verify' | 'bundle-keys'
  | 'x1i-bootanimation' | 'x1i-splash'
  | 'xl-rro-hotspot-name' | 'xl-rro-boot-strings' | 'x1i-apk';

export type SetUpOptions = Omit<ProvisionOptions, 'apk'>;

/** Temporary Copy A loader: unsigned legacy LOADER with 32 MiB read wall lifted and auto-Loader on reset. */
export const temporaryLoader: MakeLoader = async (stock) => {
  await inspectLoaderImage(stock);
  return (await patchLoaderReadLimit(stock, { autoLoader: true })).patched;
};

export async function isTemporaryLoader(copy: Uint8Array): Promise<boolean> {
  try { await patchLoaderReadLimit(copy); return false; } catch (e) { return /found 0/.test((e as Error).message); }
}

export interface X1iRecipeOptions {
  layout?: RockUsbLayout;
  patch?: (input: PatchInput) => Promise<PatchResult>;
  busybox?: (magiskApk: Uint8Array) => Promise<Uint8Array>;
  isPatched?: (boot: Uint8Array) => Promise<boolean>;
  splash?: (boot: Uint8Array, bmp: Uint8Array) => Promise<Uint8Array>;
}

type Loader = RockUsbLoader & LoaderDevice;

export function x1iRecipe(o: X1iRecipeOptions = {}): Recipe<AssetName, SetUpOptions, AppResult, Loader> {
  const layout = o.layout ?? X1I_LAYOUT;
  const copyA = copyAName(layout);
  const isPatched = o.isPatched ?? isMagiskPatched;
  return {
    fel: {
      async checkChip(dev) {
        const f = await dev.read(layout, temporaryLoader);
        const a = f.state === 'stock' ? 'stock' : f.state === 'temporary' ? 'already Kiln\'s temporary loader' : 'partly Kiln\'s temporary loader (a run stopped there)';
        return `chip ${f.chip}; GPT read (${f.gpt.partitions.length} partitions), layout OK; ${layout.loader.part}: Copy A ${a}, Copy B stock`;
      },
      loader: [],
      installAssets: ['magisk', 'x1i-rc', 'x1i-frame-sh', 'shelly-stargate-lib-sh', 'loader-sh', 'agent-lib-sh', 'x1i-agent-sh', 'update-sh', 'firstboot-sh', 'xl-verify', 'bundle-keys'],
      optionalInstallAssets: X1I_RROS.map((n) => `xl-rro-${n}` as const),
      brandingAssets: ['x1i-bootanimation', 'x1i-splash'],
      async checkpoint(dev) {
        const f = dev.found ?? await dev.read(layout, temporaryLoader);
        return { part: copyA, data: f.stock };
      },
      boot: (dev, _loader, onProgress) => dev.unlock(layout, onProgress),
      writes: { title: 'Opening the panel to Kiln', sub: `Writing a temporary loader to ${layout.loader.part} Copy A · Copy B stays as it is` },
      reconnectAskAfterMs: 15_000,
    },

    async checkLayout(link) {
      for (const [name, want] of Object.entries(layout.parts)) {
        const size = await link.partitionSize(name);
        if (size !== want.sectors * 512) throw new Error(`${name} is ${size} bytes, not ${want.sectors * 512}. Nothing was changed.`);
      }
      return 'partition sizes OK (Wall Display X1i)';
    },

    backup: {
      parts: ['gpt', layout.loader.part, copyA, 'boot', 'recovery', 'misc'],
      restore: ['boot', copyA],
      idPrefix: 'shelly-x1i-backup',
      db: 'shelly-x1i-backups',
      isPatched,
      compareBoot: compareBootImages,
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
      const [magiskApk, rc, frameSh, shellyStargateLibSh, loaderSh, agentLibSh, agentSh, updateSh, firstbootSh, verify, bundleKeys] = await Promise.all([
        asset('magisk'), asset('x1i-rc'), asset('x1i-frame-sh'), asset('shelly-stargate-lib-sh'),
        asset('loader-sh'), asset('agent-lib-sh'), asset('x1i-agent-sh'), asset('update-sh'), asset('firstboot-sh'),
        asset('xl-verify'), asset('bundle-keys'),
      ]);
      const rros: Partial<Record<(typeof X1I_RROS)[number], Uint8Array>> = {};
      for (const name of X1I_RROS) if (await has(`xl-rro-${name}`)) rros[name] = await asset(`xl-rro-${name}`);
      const overlay = x1iOverlay({
        rc, frameSh, shellyStargateLibSh, loaderSh, agentLibSh, agentSh, updateSh, firstbootSh, verify, bundleKeys, rros,
        magiskBusybox: await (o.busybox ?? ((apk) => magiskBusybox(apk, 'arm64-v8a')))(magiskApk),
        adbKeys: ctx.adbPublicKey ? new TextEncoder().encode(`${ctx.adbPublicKey}\n`) : undefined,
        bootAnimation: branding && (await has('x1i-bootanimation')) ? await asset('x1i-bootanimation') : undefined,
      });
      let boot = backup.get('boot');
      if (!boot || boot.length === 0) throw new Error('The boot backup is missing or empty; refusing to patch.');
      if (boot.length >= 2048) {
        let sec: Uint8Array | undefined;
        try { sec = bootSecond(boot); } catch { sec = undefined; }
        if (sec && isRsce(sec)) {
          const present = new Set(readBootRsce(boot).entries.map((e) => e.path));
          if (!present.has('logo_kernel.bmp') && present.has('logo90.bmp')) {
            throw new Error('This boot image has X2i orientation logos without logo_kernel.bmp (looks like a Shelly Wall Display X2i, not an X1i). Use the X2i installer — nothing was written.');
          }
        }
      }
      if (branding && (await has('x1i-splash'))) {
        boot = await (o.splash ?? replaceBootRsceLogos)(boot, await asset('x1i-splash'));
        log('splash: logo.bmp and logo_kernel.bmp replaced in the boot image\'s resources');
      }
      const patched = await (o.patch ?? patchBoot)({ boot, magiskApk, overlay, abi: 'arm64-v8a', preinitDevice: 'cache' });
      patched.log.forEach((l) => log(l));
      return patched.image;
    },

    writesBeforeBoot: async () => [],

    writesAfterBoot: async ({ backup }) => {
      const stockCopyA = backup.get(copyA);
      if (!stockCopyA || stockCopyA.length === 0) throw new Error(`The ${copyA} backup is missing or empty; refusing to restore.`);
      return [{ part: copyA, data: stockCopyA, what: 'Putting the stock loader back' }];
    },

    async restoreLoader(fb, log) {
      const stock = await fb.readPartition(copyA);
      await fb.flashVerified(copyA, stock);
      log(`${copyA} restored to stock and verified`);
      await fb.reboot();
      log('restarting into the panel\'s original software');
    },

    async setUp(panel, opts, { asset, step }) {
      return provision(panel, { ...opts, apk: await asset('x1i-apk') }, step);
    },
  };
}

export const shellyX1i = x1iRecipe();
