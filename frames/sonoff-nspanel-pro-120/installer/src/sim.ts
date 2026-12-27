// Kiln's ?demo=… and tests only; the real install is recipe.ts (and kiln.ts for Kiln's wizard). A simulated NSPanel
// Pro 120: the connect and unlock steps run the real RockUSB loader code against rockusb's FakeRockUsbDevice (the read
// wall, the two legacy loader copies, the reset into the temporary loader), the patch and the app's setup are stepped
// through with no panel. Kiln's demo path takes it beside the frame (kiln/apps/kiln/src/wizard/demo.ts); the frame
// Kiln installs never has it.
import { RockUsbInstaller, RockUsbLoader, type AppPhase, type FrameSim } from '@glassworks/kiln-core';
import { fakeNspanel, type FakeNspanel } from '../test/fakes';
import { NSPANEL_APP } from './app';
import { SIM_LAYOUT } from './stock';
import { nspanelRecipe } from './recipe';
import { loaderFrom } from './uboot';

const wait = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));

/** One simulated panel per page: the demo's connect, its restart, and its undo all reach the same device. */
let panel: Promise<FakeNspanel> | undefined;
const simulated = () => (panel ??= fakeNspanel({ layout: SIM_LAYOUT }));

const real = nspanelRecipe({ layout: SIM_LAYOUT, loaderPin: null });

/** The recipe with its device steps on the simulated Loader, and the patch and setup simulated. */
export const simRecipe: typeof real = {
  ...real,
  fel: {
    ...real.fel,
    // the demo hands over no device of its own: the loader is the simulated panel's
    async checkChip(dev) {
      const loader = new RockUsbLoader((await simulated()).device);
      loader.log = dev.log;
      Object.assign(dev, { read: loader.read.bind(loader), unlock: loader.unlock.bind(loader) });
      await wait(400);
      const info = await real.fel.checkChip(dev);
      dev.found = loader.found;
      return `${info} (simulated)`;
    },
    loader: [],
  },
  checkLayout: async () => 'partition sizes OK (simulated NSPanel Pro 120)',
  patchBoot: async ({ backup, log }) => {
    await wait(900);
    log('- simulated patch (arm64, boot header v0, the RSCE splash and the frame agent)');
    const image = backup.get('boot')!.slice();
    image[image.length - 1]! ^= 1; // kiln-core refuses a stock boot handed back unchanged
    return image;
  },
  setUp: async (_panel, opts, { step }) => {
    const phases: [AppPhase, string, number][] = [
      [{ step: 'apk', apk: 'kiosk', stage: 'copy' }, 'Install Glassworks', 600],
      [{ step: 'apk', apk: 'kiosk', stage: 'install' }, '', 2500],
      [{ step: 'home' }, 'Permissions', 600],
      [{ step: 'prefs' }, 'Home screen', 300],
      [{ step: 'start' }, 'Start the app', 400],
    ];
    for (const [phase, s, ms] of phases) {
      opts.onPhase?.(phase);
      if (s) step(s);
      await wait(ms);
    }
    const { android } = await simulated();
    android.home = android.visible = NSPANEL_APP.home;
    android.installed = android.admin = true;
    return {};
  },
};

export const kilnSim: FrameSim = {
  recipe: simRecipe,
  android: async () => (await simulated()).android,
  // The generic demo has a v2 boot image. Keep the simulated 120's v0 image and backup partitions.
  requestInstaller: async () => RockUsbInstaller.open((await simulated()).device, SIM_LAYOUT, loaderFrom(null)),
  props: {},
  installLog: [
    'chip 3326; GPT read (20 partitions), layout OK; uboot: Copy A stock, Copy B stock',
    'uboot_a flashed and verified (the temporary loader); uboot Copy B read back: stock',
    'partition sizes OK (NSPanel Pro 120)', 'boot read twice, hashes match',
    'backup nspanel-pro-120-backup-20261211-101500 stored in this browser',
    'patched boot 4c1e…a0b7 (from 3a7f…91c2)', 'boot flashed and verified',
    'uboot_a flashed and verified (the stock loader); uboot Copy B read back: stock',
  ],
  backupInfo: '6 partitions · 106 MiB',
  panes: [
    { id: 'assist', title: 'Voice', detail: 'Ask for things out loud', on: true },
    { id: 'sendspin', title: 'Music', detail: 'Play music here', on: true },
    { id: 'notifications', title: 'Notifications', detail: 'Alerts from your home', on: false },
  ],
};
