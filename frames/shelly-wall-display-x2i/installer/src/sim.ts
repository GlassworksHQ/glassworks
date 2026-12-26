// Kiln's ?demo=… and tests only; the real install is recipe.ts (and kiln.ts for Kiln's wizard).
import { RockUsbLoader, type AppPhase, type FrameSim } from '@glassworks/kiln-core';
import { FakeX2iAndroid, fakeX2i, type FakeX2i } from '../test/fakes';
import { HOME, PKG, VENDOR_APPS } from './app';
import { SIM_LAYOUT } from './layout';
import { x2iRecipe } from './recipe';
import { UPDATE_SERVICE_PROP } from './updates';

const wait = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));

let panel: Promise<FakeX2i> | undefined;
const simulated = () => (panel ??= fakeX2i({ layout: SIM_LAYOUT }));
const demoAndroid = Object.assign(new FakeX2iAndroid(), {
  rebootToLoader: async () => { await wait(150); },
});

const real = x2iRecipe({ layout: SIM_LAYOUT });

export const simRecipe: typeof real = {
  ...real,
  fel: {
    ...real.fel,
    async checkChip(dev) {
      const loader = new RockUsbLoader((await simulated()).device);
      loader.log = dev.log;
      Object.assign(dev, { read: loader.read.bind(loader), unlock: loader.unlock.bind(loader) });
      await wait(400);
      return `${await real.fel.checkChip(dev)} (simulated)`;
    },
    loader: [],
  },
  checkLayout: async () => 'partition sizes OK (simulated Wall Display X2i)',
  patchBoot: async ({ backup, log }) => {
    await wait(900);
    log('- simulated patch (arm64, preinit on cache)');
    const raw = backup.get('boot');
    if (!raw || raw.length === 0) throw new Error('Simulated boot patch requires a non-empty boot backup');
    const image = raw.slice();
    image[image.length - 1] = (image[image.length - 1] ?? 0) ^ 1;
    return image;
  },
  setUp: async (_panel, opts, { step }) => {
    const phases: [AppPhase, string, number][] = [
      [{ step: 'apk', apk: 'glassworks', stage: 'copy' }, 'Install Glassworks', 600],
      [{ step: 'apk', apk: 'glassworks', stage: 'install' }, '', 2500],
      [{ step: 'home' }, 'Permissions', 600],
      [{ step: 'prefs' }, 'Shelly\'s launcher', 300],
      [{ step: 'start' }, 'Start the app', 400],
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
    'chip 3326; GPT read (6 partitions), layout OK; uboot: Copy A stock, Copy B stock',
    'uboot_a flashed and verified (the temporary loader); uboot Copy B read back: stock',
    'partition sizes OK (Wall Display X2i)', 'boot read twice, hashes match',
    'backup shelly-x2i-backup-20261225-131840 stored in this browser', 'patched boot 8c85…5979 (from e519…412c)',
    'boot flashed and verified', 'uboot Copy B read back: stock', 'uboot_a flashed and verified',
  ],
  backupInfo: '6 partitions · 146 MiB',
  panes: [
    { id: 'assist', title: 'Voice', detail: 'Ask for things out loud', on: true },
    { id: 'sendspin', title: 'Music', detail: 'Play music here', on: true },
    { id: 'notifications', title: 'Notifications', detail: 'Alerts from your home', on: true },
  ],
};
