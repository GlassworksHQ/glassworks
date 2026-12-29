// The Shelly Wall Display X2i for Kiln's wizard, over its RockUSB Loader (legacy LOADER U-Boot + Android 11 boot v2).
import {
  bootSecond, checkSplashBmp, compareBootImages, isMagiskPatched, isRsce, isWholeBootImage, magiskBusybox, patchBoot, readBootRsce, replaceBootRsceEntries,
  type PatchInput, type PatchResult,
} from '@glassworks/bootpatch';
import {
  BackupRefused, RockUsbLoader, copyAName,
  type AppResult, type LoaderDevice, type MakeLoader, type PatchContext, type Recipe, type RockUsbLayout,
} from '@glassworks/kiln-core';
import { inspectLoaderImage, patchLoaderReadLimit } from '@glassworks/rockusb';
import { X2I_LAYOUT } from './layout';
import { X2I_RROS, x2iOverlay } from './overlay';
import { provision, type ProvisionOptions } from './provision';
import { buildX2iSplashes } from './splash';

export type AssetName =
  | 'magisk' | 'x2i-rc' | 'x2i-frame-sh' | 'shelly-stargate-lib-sh'
  | 'loader-sh' | 'agent-lib-sh' | 'x2i-agent-sh' | 'update-sh' | 'firstboot-sh'
  | 'xl-verify' | 'bundle-keys'
  | 'x2i-bootanimation' | 'x2i-splash'
  | 'xl-rro-hotspot-name' | 'xl-rro-boot-strings' | 'x2i-apk';

export type SetUpOptions = Omit<ProvisionOptions, 'apk'>;

/** Orientation splash entries X2i's U-Boot selects from RSCE (no logo_kernel.bmp on stock Jenna, checked 2026-12-25). */
export const X2I_RSCE_LOGOS = ['logo.bmp', 'logo90.bmp', 'logo180.bmp', 'logo270.bmp'] as const;

/**
 * Verifies a Rockchip RSCE boot image matches the X2i's 4-logo layout (and not the X1i's logo_kernel.bmp layout).
 * Both panels report RK3326 with an identical GPT, so checking the RSCE entries prevents cross-flashing in Loader mode.
 */
export function assertX2iBootRsce(boot: Uint8Array): void {
  if (boot.length < 2048) return;
  let sec: Uint8Array;
  try { sec = bootSecond(boot); } catch { return; }
  if (!isRsce(sec)) return;
  const present = new Set(readBootRsce(boot).entries.map((e) => e.path));
  if (present.has('logo_kernel.bmp')) {
    throw new Error('This boot image has logo_kernel.bmp (looks like a Shelly Wall Display X1i or XL, not an X2i). Use that panel\'s installer — nothing was written.');
  }
  const missing = X2I_RSCE_LOGOS.filter((n) => !present.has(n));
  if (missing.length) {
    throw new Error(`This boot image is missing X2i splash entries (${missing.join(', ')}). Nothing was written.`);
  }
}

/**
 * Replaces all four orientation splash entries in X2i's RSCE container (reclaiming ~6 MiB from stock's 24-bit BMPs)
 * with properly rotated BMPs matching U-Boot's 0°/90°/180°/270° accelerometer selection.
 */
export async function replaceX2iRsceLogos(boot: Uint8Array, bmp: Uint8Array): Promise<Uint8Array> {
  assertX2iBootRsce(boot);
  checkSplashBmp(bmp);
  return replaceBootRsceEntries(boot, buildX2iSplashes(bmp));
}

/** Temporary Copy A loader: unsigned legacy LOADER with 32 MiB read wall lifted and auto-Loader on reset. */
export const temporaryLoader: MakeLoader = async (stock) => {
  await inspectLoaderImage(stock);
  return (await patchLoaderReadLimit(stock, { autoLoader: true })).patched;
};

export async function isTemporaryLoader(copy: Uint8Array): Promise<boolean> {
  try { await patchLoaderReadLimit(copy); return false; } catch (e) { return /found 0/.test((e as Error).message); }
}

export interface X2iRecipeOptions {
  layout?: RockUsbLayout;
  patch?: (input: PatchInput) => Promise<PatchResult>;
  busybox?: (magiskApk: Uint8Array) => Promise<Uint8Array>;
  isPatched?: (boot: Uint8Array) => Promise<boolean>;
  splash?: (boot: Uint8Array, bmp: Uint8Array) => Promise<Uint8Array>;
}

type Loader = RockUsbLoader & LoaderDevice;

export function x2iRecipe(o: X2iRecipeOptions = {}): Recipe<AssetName, SetUpOptions, AppResult, Loader> {
  const layout = o.layout ?? X2I_LAYOUT;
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
      installAssets: ['magisk', 'x2i-rc', 'x2i-frame-sh', 'shelly-stargate-lib-sh', 'loader-sh', 'agent-lib-sh', 'x2i-agent-sh', 'update-sh', 'firstboot-sh', 'xl-verify', 'bundle-keys'],
      optionalInstallAssets: X2I_RROS.map((n) => `xl-rro-${n}` as const),
      brandingAssets: ['x2i-bootanimation', 'x2i-splash'],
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
      return 'partition sizes OK (Wall Display X2i)';
    },

    backup: {
      parts: ['gpt', layout.loader.part, copyA, 'boot', 'recovery', 'misc'],
      restore: ['boot', copyA],
      idPrefix: 'shelly-x2i-backup',
      db: 'shelly-x2i-backups',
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
        asset('magisk'), asset('x2i-rc'), asset('x2i-frame-sh'), asset('shelly-stargate-lib-sh'),
        asset('loader-sh'), asset('agent-lib-sh'), asset('x2i-agent-sh'), asset('update-sh'), asset('firstboot-sh'),
        asset('xl-verify'), asset('bundle-keys'),
      ]);
      const rros: Partial<Record<(typeof X2I_RROS)[number], Uint8Array>> = {};
      for (const name of X2I_RROS) if (await has(`xl-rro-${name}`)) rros[name] = await asset(`xl-rro-${name}`);
      const overlay = x2iOverlay({
        rc, frameSh, shellyStargateLibSh, loaderSh, agentLibSh, agentSh, updateSh, firstbootSh, verify, bundleKeys, rros,
        magiskBusybox: await (o.busybox ?? ((apk) => magiskBusybox(apk, 'arm64-v8a')))(magiskApk),
        adbKeys: ctx.adbPublicKey ? new TextEncoder().encode(`${ctx.adbPublicKey}\n`) : undefined,
        bootAnimation: branding && (await has('x2i-bootanimation')) ? await asset('x2i-bootanimation') : undefined,
      });
      let boot = backup.get('boot');
      if (!boot || boot.length === 0) throw new Error('The boot backup is missing or empty; refusing to patch.');
      assertX2iBootRsce(boot);
      if (branding && (await has('x2i-splash'))) {
        boot = await (o.splash ?? replaceX2iRsceLogos)(boot, await asset('x2i-splash'));
        log('splash: boot logos replaced in the boot image\'s resources');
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
      return provision(panel, { ...opts, apk: await asset('x2i-apk') }, step);
    },
  };
}

export const shellyX2i = x2iRecipe();
