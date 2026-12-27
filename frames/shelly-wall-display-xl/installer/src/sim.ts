// Kiln's ?demo=… and tests only; the real install is recipe.ts (and kiln.ts for Kiln's wizard). A simulated Wall Display
// XL: the connect and unlock steps run the real RockUSB loader code against rockusb's FakeRockUsbDevice (the read wall,
// the two loader copies, the reset into the temporary loader), the patch and the app's setup are stepped through with
// no panel. Kiln's demo path takes it beside the frame (kiln/apps/kiln/src/wizard/demo.ts); the frame Kiln installs
// never has it.
import { RockUsbLoader, type AppPhase, type FrameSim } from '@glassworks/kiln-core';
import { FakeXlAndroid, fakeXl, type FakeXl } from '../test/fakes';
import { HOME, PKG, VENDOR_APPS } from './app';
import { SIM_LAYOUT } from './layout';
import { xlRecipe } from './recipe';
import { UPDATE_SERVICE_PROP } from './updates';

const wait = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));

/** One simulated panel per page: the demo's connect, its restart, and its undo all reach the same device. */
let panel: Promise<FakeXl> | undefined;
const simulated = () => (panel ??= fakeXl({ layout: SIM_LAYOUT }));
const demoAndroid = new FakeXlAndroid();

const real = xlRecipe({ layout: SIM_LAYOUT });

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
      return `${await real.fel.checkChip(dev)} (simulated)`;
    },
    // the demo's own fastboot stands in for the installer link after the restart
    loader: [],
  },
  checkLayout: async () => 'partition sizes OK (simulated Wall Display XL)',
  patchBoot: async ({ backup, log }) => {
    await wait(900);
    log('- simulated patch (arm64, preinit on cache)');
    const image = backup.get('boot')!.slice();
    image[image.length - 1]! ^= 1; // kiln-core refuses a stock boot handed back unchanged
    return image;
  },
  setUp: async (_panel, opts, { step }) => {
    const phases: [AppPhase, string, number][] = [
      [{ step: 'apk', apk: 'glassworks', stage: 'copy' }, 'Install Glassworks', 600], [{ step: 'apk', apk: 'glassworks', stage: 'install' }, '', 2500],
      [{ step: 'home' }, 'Permissions', 600], [{ step: 'prefs' }, 'Shelly\'s launcher', 300], [{ step: 'start' }, 'Start the app', 400],
    ];
    for (const [phase, s, ms] of phases) {
      opts.onPhase?.(phase);
      if (s) step(s);
      await wait(ms);
    }
    demoAndroid.installed.add(PKG);
    for (const pkg of VENDOR_APPS) demoAndroid.disabled.add(pkg);
    demoAndroid.admin = true;
    demoAndroid.deviceOwner = true;
    demoAndroid.vendorDeviceOwner = false;
    demoAndroid.home = HOME;
    return {};
  },
};

export const kilnSim: FrameSim = {
  recipe: simRecipe,
  android: async () => demoAndroid,
  props: { [UPDATE_SERVICE_PROP]: '1' },
  installLog: [
    'chip 3566; GPT read (6 partitions), layout OK; uboot: Copy A stock, Copy B stock',
    'uboot_a flashed and verified (the temporary loader); uboot Copy B read back: stock',
    'partition sizes OK (Wall Display XL)', 'boot read twice, hashes match',
    'backup shelly-xl-backup-20261130-101500 stored in this browser', 'patched boot 4c1e…a0b7 (from 3a7f…91c2)',
    'boot flashed and verified', 'uboot Copy B read back: stock', 'uboot_a flashed and verified',
  ],
  backupInfo: '5 partitions · 177 MiB',
  panes: [
    { id: 'assist', title: 'Voice', detail: 'Ask for things out loud', on: true },
    { id: 'sendspin', title: 'Music', detail: 'Play music here', on: true },
    { id: 'notifications', title: 'Notifications', detail: 'Alerts from your home', on: true },
  ],
};
