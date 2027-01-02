// Kiln's ?demo=… and tests only; the real install is recipe.ts (and kiln.ts for Kiln's wizard).
import { RockUsbMaskromLoader, type AppPhase, type FrameSim } from '@glassworks/kiln-core';
import { FakeVthAndroid, fakeVth, type FakeVth } from '../test/fakes';
import { HOME, PKG, VENDOR_APPS } from './app';
import { SIM_LAYOUT } from './layout';
import { vthRecipe } from './recipe';
import { UPDATE_SERVICE_PROP } from './updates';

const wait = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));

let panel: Promise<FakeVth> | undefined;
const simulated = () => (panel ??= fakeVth({ layout: SIM_LAYOUT }));
const demoAndroid = Object.assign(new FakeVthAndroid(), {
  rebootToLoader: async () => { await wait(150); },
});

const real = vthRecipe({ layout: SIM_LAYOUT });

export const simRecipe: typeof real = {
  ...real,
  fel: {
    ...real.fel,
    async checkChip(dev) {
      const loader = new RockUsbMaskromLoader((await simulated()).device, async () => {});
      loader.log = dev.log;
      Object.assign(dev, { check: loader.check.bind(loader), handoff: loader.handoff.bind(loader) });
      await wait(400);
      return `${await real.fel.checkChip(dev)} (simulated)`;
    },
    loader: [],
    boot: async (dev, _loader, onProgress) => {
      onProgress(0.5);
      await wait(300);
      onProgress(1);
      dev.log('restarting from RAM usbplug into stock U-Boot Loader (simulated)');
    },
  },
  checkLayout: async () => 'partition sizes OK (simulated Dahua VTH5341G-W)',
  patchBoot: async ({ backup, log }) => {
    await wait(900);
    log('- simulated patch (arm64, header v0, preinit on cache)');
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
      [{ step: 'home' }, 'Dahua apps', 600],
      [{ step: 'prefs' }, 'Home screen', 300],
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
    demoAndroid.home = HOME;
    return {};
  },
};

export const kilnSim: FrameSim = {
  recipe: simRecipe,
  versionCheck: {
    async requestReader(looks, signal) {
      const { unknownPanel } = await import('../test/unknown-version');
      return (await unknownPanel({ pace: 8 })).reader(looks, signal);
    },
    patch: async (backup, branding) => (await import('../test/unknown-version')).madeUpPatch(backup, branding),
  },
  android: async () => demoAndroid,
  props: { [UPDATE_SERVICE_PROP]: '1' },
  installLog: [
    'Rockchip MaskROM ready (will load unmodified RAM usbplug and restart into stock U-Boot Loader; zero flash writes)',
    'DDR and usbplug downloaded to RAM',
    'restarting from RAM usbplug into stock U-Boot Loader',
    'partition sizes OK (Dahua VTH5341G-W)',
    'boot read twice, hashes match',
    'backup dahua-vth5341g-backup-20261226-233000 stored in this browser',
    'patched boot e0a3…af9d (from c485…d1f5)',
    'boot flashed and verified',
  ],
  backupInfo: '6 files · 120 MiB',
  panes: [
    { id: 'assist', title: 'Voice', detail: 'Ask for things out loud', on: true },
    { id: 'sendspin', title: 'Music', detail: 'Play music here', on: true },
    { id: 'notifications', title: 'Notifications', detail: 'Alerts from your home', on: true },
  ],
};
