// Kiln's ?demo=… and tests only; the real install is recipe.ts (and kiln.ts for Kiln's wizard).
import { RockUsbLoader, type AppPhase, type FrameSim } from '@glassworks/kiln-core';
import { fakeGen2, type FakeGen2 } from '../test/fakes';
import { SIM_LAYOUT } from './layout';
import { gen2Recipe } from './recipe';
import { UPDATE_SERVICE_PROP } from './updates';

const wait = (ms: number) => new Promise<void>((r) => { setTimeout(r, ms); });

let panel: Promise<FakeGen2> | undefined;
const simulated = () => (panel ??= fakeGen2({ layout: SIM_LAYOUT }));

const real = gen2Recipe({ layout: SIM_LAYOUT });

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
  checkLayout: async () => 'partition sizes OK (simulated SONOFF NSPanel Pro (Gen 2))',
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
      [{ step: 'prefs' }, 'SONOFF\'s app', 300],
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
    'chip 3326; GPT read (7 partitions), layout OK; uboot: Copy A stock, Copy B stock',
    'uboot_a flashed and verified (the temporary loader); uboot Copy B read back: stock',
    'partition sizes OK (SONOFF NSPanel Pro (Gen 2))', 'boot read twice, hashes match',
    'backup sonoff-gen2-backup-20261221-120000 stored in this browser', 'patched boot 8c85…5979 (from cb3b…7ad5)',
    'boot flashed and verified', 'uboot Copy B read back: stock', 'uboot_a flashed and verified',
  ],
  backupInfo: '5 partitions · 146 MiB',
  panes: [
    { id: 'assist', title: 'Voice', detail: 'Ask for things out loud', on: true },
    { id: 'sendspin', title: 'Music', detail: 'Play music here', on: true },
    { id: 'notifications', title: 'Notifications', detail: 'Alerts from your home', on: true },
    { id: 'relay', title: 'Relays', detail: 'Two built-in mains relays', on: true },
    { id: 'radio', title: 'Radio', detail: 'Zigbee or Thread radio', on: true },
  ],
};
