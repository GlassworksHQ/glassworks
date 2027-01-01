// Kiln's ?demo=… and tests only; the real install is recipe.ts + kiln.ts.
import type { AppPhase, FrameSim } from '@glassworks/kiln-core';
import { MIRROR11_GPT_NAMES, UBOOT_ENV_SIZE, blankUbootEnv, buildUbootEnvImage } from './layout';
import { mirror11Recipe } from './recipe';
import { UPDATE_SERVICE_PROP } from './updates';

const wait = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));
const real = mirror11Recipe();

export const simRecipe: typeof real = {
  ...real,
  fel: {
    ...real.fel,
    loader: [],
    async checkChip(dev) {
      // one start that Kiln misses, and the next one caught: what the page shows while the person uses the switch
      for (const heard of ['nothing', 'talking', 'started', 'talking'] as const) {
        dev.heard?.(heard);
        await wait(dev.heard ? 1500 : 100);
      }
      dev.heard?.(undefined);
      return `NXP i.MX8M Mini U-Boot OK (${MIRROR11_GPT_NAMES.length} GPT partitions verified, zero writes) (simulated)`;
    },
    async boot(_dev, _loader, onProgress) {
      onProgress(0.5);
      await wait(500);
      onProgress(1);
    },
  },
  checkLayout: async () => 'partition sizes OK (simulated lululemon Studio Mirror 1.1)',
  patchBoot: async ({ backup, log }) => {
    await wait(800);
    log('- simulated patch (header v1, arm64, preinit on metadata)');
    const image = backup.get('boot')!.slice();
    image[image.length - 1]! ^= 1;
    return image;
  },
  writesAfterBoot: async () => [{
    part: 'uboot_env',
    data: buildUbootEnvImage({ glassworks_frame: 'lululemon-mirror-1.1', bootdelay: '2', bootcmd: 'booti' }),
    what: 'Enabling persistent boot from boot_b (simulated)',
  }],
  setUp: async (_panel, opts, { step }) => {
    const phases: [AppPhase, string, number][] = [
      [{ step: 'apk', apk: 'glassworks', stage: 'copy' }, 'Install Glassworks', 500],
      [{ step: 'apk', apk: 'glassworks', stage: 'install' }, '', 1500],
      [{ step: 'home' }, 'Mirror\'s apps', 400],
      [{ step: 'prefs' }, 'Home screen', 300],
      [{ step: 'start' }, 'Start the app', 400],
    ];
    for (const [phase, s, ms] of phases) {
      opts.onPhase?.(phase);
      if (s) step(s);
      await wait(ms);
    }
    return {};
  },
};

export const kilnSim: FrameSim = {
  recipe: simRecipe,
  props: { [UPDATE_SERVICE_PROP]: '1' },
  installLog: [
    'NXP i.MX8M Mini U-Boot OK (12 GPT partitions verified, zero writes)',
    'RAM-only helper booted onto /dev/block/ram0 (dm-verity OK)',
    'partition sizes OK (lululemon Studio Mirror 1.1)',
    'boot read twice, hashes match (64 MiB)',
    'backup mirror11-backup-20261212-200000 stored in this browser',
    'patched boot (header v1, arm64, Magisk + 12 overlay files)',
    'boot_b flashed and verified byte-for-byte',
    'uboot_env (4 KiB at 0x400000) flashed and verified',
  ],
  backupInfo: `6 files · 137 MiB (stock uboot_env ${UBOOT_ENV_SIZE} B blank: ${blankUbootEnv().byteLength} B)`,
  panes: [
    { id: 'assist', title: 'Voice', detail: 'Ask for things out loud', on: true },
    { id: 'sendspin', title: 'Music', detail: 'Play music here', on: true },
    { id: 'notifications', title: 'Notifications', detail: 'Alerts from your home', on: true },
  ],
};
