// The Dahua VTH5341G-W for Kiln's wizard: PX30 MaskROM RAM handoff into stock U-Boot RockUSB Loader (no 32 MiB read wall,
// no uboot writes) + Android 8.1 header v0 Magisk boot patch.
import {
  bootSecond, checkSplashBmp, compareBootImages, isMagiskPatched, isRsce, isWholeBootImage, magiskBusybox, patchBoot, readBootRsce, replaceBootRsceEntries,
  type PatchInput, type PatchResult,
} from '@glassworks/bootpatch';
import {
  RockUsbMaskromLoader,
  type AppResult, type LoaderDevice, type PatchContext, type Recipe, type RockUsbDirectLayout,
} from '@glassworks/kiln-core';
import { VTH_LAYOUT } from './layout';
import { vthOverlay } from './overlay';
import { provision, type ProvisionOptions } from './provision';

export type AssetName =
  | 'px30-ddr' | 'px30-usbplug'
  | 'magisk' | 'vth-rc' | 'vth-frame-sh'
  | 'loader-sh' | 'agent-lib-sh' | 'vth-agent-sh' | 'update-sh' | 'firstboot-sh'
  | 'xl-verify' | 'bundle-keys'
  | 'vth-bootanimation' | 'vth-splash'
  | 'vth-rro-hotspot-name' | 'vth-rro-boot-strings'
  | 'vth-apk';

export type SetUpOptions = Omit<ProvisionOptions, 'apk'>;

export const VTH_RSCE_LOGOS = ['logo.bmp', 'logo_kernel.bmp'] as const;

export function assertVthBootRsce(boot: Uint8Array): void {
  if (boot.length < 2048) return;
  let sec: Uint8Array;
  try { sec = bootSecond(boot); } catch { return; }
  if (!isRsce(sec)) return;
  const present = new Set(readBootRsce(boot).entries.map((e) => e.path));
  const missing = VTH_RSCE_LOGOS.filter((n) => !present.has(n));
  if (missing.length) {
    throw new Error(`This boot image is missing expected splash entries (${missing.join(', ')}). Nothing was written.`);
  }
}

export async function replaceVthRsceLogos(boot: Uint8Array, bmp: Uint8Array): Promise<Uint8Array> {
  assertVthBootRsce(boot);
  checkSplashBmp(bmp);
  return replaceBootRsceEntries(boot, { 'logo.bmp': bmp, 'logo_kernel.bmp': bmp });
}

export interface VthRecipeOptions {
  layout?: RockUsbDirectLayout;
  patch?: (input: PatchInput) => Promise<PatchResult>;
  busybox?: (magiskApk: Uint8Array) => Promise<Uint8Array>;
  isPatched?: (boot: Uint8Array) => Promise<boolean>;
  splash?: (boot: Uint8Array, bmp: Uint8Array) => Promise<Uint8Array>;
}

type Loader = RockUsbMaskromLoader & LoaderDevice;

export function vthRecipe(o: VthRecipeOptions = {}): Recipe<AssetName, SetUpOptions, AppResult, Loader> {
  const layout = o.layout ?? VTH_LAYOUT;
  const isPatched = o.isPatched ?? ((b: Uint8Array) => isMagiskPatched(b, 0));
  return {
    fel: {
      checkChip: (dev) => dev.check(layout),
      loader: ['px30-ddr', 'px30-usbplug'],
      installAssets: ['magisk', 'vth-rc', 'vth-frame-sh', 'loader-sh', 'agent-lib-sh', 'vth-agent-sh', 'update-sh', 'firstboot-sh', 'xl-verify', 'bundle-keys'],
      brandingAssets: ['vth-bootanimation', 'vth-splash', 'vth-rro-hotspot-name', 'vth-rro-boot-strings'],
      boot: (dev, [ddr, usbplug], onProgress, ask) => {
        if (!ddr || !usbplug) throw new Error('Missing PX30 MaskROM RAM loader assets.');
        return dev.handoff(ddr, usbplug, onProgress, ask);
      },
      reconnectAskAfterMs: 15_000,
    },

    async checkLayout(link) {
      for (const [name, want] of Object.entries(layout.parts)) {
        const size = await link.partitionSize(name);
        if (size !== want.sectors * 512) throw new Error(`${name} is ${size} bytes, not ${want.sectors * 512}. Nothing was changed.`);
      }
      return 'partition sizes OK (Dahua VTH5341G-W)';
    },

    backup: {
      parts: ['gpt', 'uboot', 'misc', 'resource', 'boot', 'recovery'],
      restore: ['boot'],
      idPrefix: 'dahua-vth5341g-backup',
      db: 'dahua-vth5341g-backups',
      isPatched,
      compareBoot: compareBootImages,
      isWholeBoot: isWholeBootImage,
    },

    patching: 'Adding root, the frame agent, Dahua debloat, and Glassworks\' boot screens',

    async patchBoot(ctx: PatchContext<AssetName>) {
      const { backup, asset, branding, log } = ctx;
      const has = async (n: AssetName) => (await ctx.hasAsset?.(n)) ?? false;
      const [magiskApk, rc, frameSh, loaderSh, agentLibSh, agentSh, updateSh, firstbootSh, verify, bundleKeys] = await Promise.all([
        asset('magisk'), asset('vth-rc'), asset('vth-frame-sh'),
        asset('loader-sh'), asset('agent-lib-sh'), asset('vth-agent-sh'), asset('update-sh'), asset('firstboot-sh'),
        asset('xl-verify'), asset('bundle-keys'),
      ]);
      const overlay = vthOverlay({
        rc, frameSh, loaderSh, agentLibSh, agentSh, updateSh, firstbootSh, verify, bundleKeys,
        magiskBusybox: await (o.busybox ?? ((apk) => magiskBusybox(apk, 'arm64-v8a')))(magiskApk),
        adbKeys: ctx.adbPublicKey ? new TextEncoder().encode(`${ctx.adbPublicKey}\n`) : undefined,
        bootAnimation: branding && (await has('vth-bootanimation')) ? await asset('vth-bootanimation') : undefined,
        hotspotName: branding && (await has('vth-rro-hotspot-name')) ? await asset('vth-rro-hotspot-name') : undefined,
        bootStrings: branding && (await has('vth-rro-boot-strings')) ? await asset('vth-rro-boot-strings') : undefined,
      });
      let boot = backup.get('boot');
      if (!boot || boot.length === 0) throw new Error('The boot backup is missing or empty; refusing to patch.');
      assertVthBootRsce(boot);
      if (branding && (await has('vth-splash'))) {
        boot = await (o.splash ?? replaceVthRsceLogos)(boot, await asset('vth-splash'));
        log('splash: boot logos replaced in the boot image\'s resources');
      }
      const patched = await (o.patch ?? patchBoot)({
        boot,
        headerVersion: 0,
        magiskApk,
        overlay,
        abi: 'arm64-v8a',
        preinitDevice: 'cache',
      });
      patched.log.forEach((l) => log(l));
      return patched.image;
    },

    writesBeforeBoot: async () => [],
    writesAfterBoot: async () => [],

    async setUp(panel, opts, { asset, step }) {
      return provision(panel, { ...opts, apk: await asset('vth-apk') }, step);
    },
  };
}

export const dahuaVth5341g = vthRecipe();
