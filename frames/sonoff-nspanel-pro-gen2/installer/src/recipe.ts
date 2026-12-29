// The SONOFF NSPanel Pro (Gen 2) for Kiln's wizard, over its RockUSB Loader (legacy LOADER U-Boot + Android 11 boot v2).
import {
  RSCE_LOGOS, compareBootImages, isMagiskPatched, isWholeBootImage, magiskBusybox, patchBoot, readBootRsce, replaceBootRsceLogos, type PatchInput, type PatchResult,
} from '@glassworks/bootpatch';
import {
  BackupRefused, RockUsbLoader, copyAName,
  type AppResult, type LoaderDevice, type MakeLoader, type PatchContext, type Recipe, type RockUsbLayout,
} from '@glassworks/kiln-core';
import { inspectLoaderImage, patchLoaderReadLimit } from '@glassworks/rockusb';
import { GEN2_LAYOUT } from './layout';
import { GEN2_RROS, gen2Overlay } from './overlay';
import { provision, type ProvisionOptions } from './provision';

export type AssetName =
  | 'magisk' | 'gen2-rc' | 'gen2-frame-sh' | 'loader-sh' | 'agent-lib-sh'
  | 'gen2-agent-sh' | 'ns-radio-sh' | 'ns-serial-bridge'
  | 'ns-modes-sh' | 'ns-radio-tool' | 'ns-otbr-agent' | 'ns-ot-ctl'
  | 'gen2-ncp' | 'gen2-rcp' | 'gen2-router'
  | 'update-sh' | 'firstboot-sh'
  | 'xl-verify' | 'bundle-keys'
  | 'gen2-bootanimation' | 'gen2-splash'
  | 'xl-rro-hotspot-name' | 'xl-rro-boot-strings' | 'gen2-apk';

export type SetUpOptions = Omit<ProvisionOptions, 'apk'>;

/** Temporary Copy A loader: unsigned legacy LOADER with 32 MiB read wall lifted and auto-Loader on reset. */
export const temporaryLoader: MakeLoader = async (stock) => {
  await inspectLoaderImage(stock);
  return (await patchLoaderReadLimit(stock, { autoLoader: true })).patched;
};

export async function isTemporaryLoader(copy: Uint8Array): Promise<boolean> {
  try { await patchLoaderReadLimit(copy); return false; } catch (e) { return /found 0/.test((e as Error).message); }
}

export interface Gen2RecipeOptions {
  layout?: RockUsbLayout;
  patch?: (input: PatchInput) => Promise<PatchResult>;
  busybox?: (magiskApk: Uint8Array) => Promise<Uint8Array>;
  isPatched?: (boot: Uint8Array) => Promise<boolean>;
  splash?: (boot: Uint8Array, bmp: Uint8Array, names: readonly string[]) => Promise<Uint8Array>;
}

type Loader = RockUsbLoader & LoaderDevice;

/**
 * The splash logos to replace: both of Rockchip's, or `logo.bmp` alone when the image has no `logo_kernel.bmp`
 * (SONOFF 4.10.0 dropped it; whether the kernel then keeps U-Boot's logo up is untested). Without `logo.bmp`, both,
 * so the swap refuses.
 */
export function splashLogos(boot: Uint8Array): readonly string[] {
  let present: Set<string>;
  try { present = new Set(readBootRsce(boot).entries.map((e) => e.path)); } catch { return RSCE_LOGOS; }
  return present.has('logo.bmp') ? RSCE_LOGOS.filter((n) => present.has(n)) : RSCE_LOGOS;
}

export function gen2Recipe(o: Gen2RecipeOptions = {}): Recipe<AssetName, SetUpOptions, AppResult, Loader> {
  const layout = o.layout ?? GEN2_LAYOUT;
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
      installAssets: [
        'magisk', 'gen2-rc', 'gen2-frame-sh', 'loader-sh', 'agent-lib-sh', 'gen2-agent-sh',
        'ns-radio-sh', 'ns-serial-bridge', 'ns-modes-sh', 'ns-radio-tool', 'ns-otbr-agent', 'ns-ot-ctl',
        'gen2-ncp', 'gen2-rcp', 'gen2-router',
        'update-sh', 'firstboot-sh', 'xl-verify', 'bundle-keys',
      ],
      optionalInstallAssets: GEN2_RROS.map((n) => `xl-rro-${n}` as const),
      brandingAssets: ['gen2-bootanimation', 'gen2-splash'],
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
      return 'partition sizes OK (SONOFF NSPanel Pro (Gen 2))';
    },

    backup: {
      parts: ['gpt', layout.loader.part, copyA, 'boot', 'recovery', 'misc'],
      restore: ['boot', copyA],
      idPrefix: 'sonoff-gen2-backup',
      db: 'sonoff-gen2-backups',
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
      const [magiskApk, rc, frameSh, loaderSh, agentLibSh, agentSh, radioSh, serialBridge, updateSh, firstbootSh, verify, bundleKeys] = await Promise.all([
        asset('magisk'), asset('gen2-rc'), asset('gen2-frame-sh'), asset('loader-sh'), asset('agent-lib-sh'),
        asset('gen2-agent-sh'), asset('ns-radio-sh'), asset('ns-serial-bridge'), asset('update-sh'), asset('firstboot-sh'),
        asset('xl-verify'), asset('bundle-keys'),
      ]);
      const [modesSh, radioTool, otbrAgent, otCtl, ncp, rcp, router] = await Promise.all([
        asset('ns-modes-sh'), asset('ns-radio-tool'), asset('ns-otbr-agent'), asset('ns-ot-ctl'),
        asset('gen2-ncp'), asset('gen2-rcp'), asset('gen2-router'),
      ]);
      const rros: Partial<Record<(typeof GEN2_RROS)[number], Uint8Array>> = {};
      for (const name of GEN2_RROS) if (await has(`xl-rro-${name}`)) rros[name] = await asset(`xl-rro-${name}`);
      const overlay = gen2Overlay({
        rc, frameSh, loaderSh, agentLibSh, agentSh, radioSh, serialBridge,
        modesSh, radioTool, otbrAgent, otCtl, ncp, rcp, router,
        updateSh, firstbootSh, verify, bundleKeys, rros,
        magiskBusybox: await (o.busybox ?? ((apk) => magiskBusybox(apk, 'arm64-v8a')))(magiskApk),
        adbKeys: ctx.adbPublicKey ? new TextEncoder().encode(`${ctx.adbPublicKey}\n`) : undefined,
        bootAnimation: branding && (await has('gen2-bootanimation')) ? await asset('gen2-bootanimation') : undefined,
      });
      let boot = backup.get('boot');
      if (!boot || boot.length === 0) throw new Error('The boot backup is missing or empty; refusing to patch.');
      if (branding && (await has('gen2-splash'))) {
        const names = splashLogos(boot);
        boot = await (o.splash ?? replaceBootRsceLogos)(boot, await asset('gen2-splash'), names);
        log(`splash: ${names.join(' and ')} replaced in the boot image's resources`);
      }
      const patched = await (o.patch ?? patchBoot)({ boot, magiskApk, overlay, abi: 'arm64-v8a', preinitDevice: 'cache' });
      patched.log.forEach((l) => { log(l); });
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
      return provision(panel, { ...opts, apk: await asset('gen2-apk') }, step);
    },
  };
}

export const sonoffGen2 = gen2Recipe();
