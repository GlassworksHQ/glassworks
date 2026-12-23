import { describe, expect, it } from 'vitest';
import { RockUsbInstaller, RockUsbLoader } from '@glassworks/kiln-core';
import { SIM_LAYOUT } from '../src/layout';
import { gen2Recipe, isTemporaryLoader, temporaryLoader } from '../src/recipe';
import { fakeGen2, loaders } from './fakes';

describe('gen2Recipe', () => {
  it('lifts the 32 MiB read wall on Copy A only and verifies partition sizes', async () => {
    const x = await fakeGen2({ layout: SIM_LAYOUT });
    const recipe = gen2Recipe({ layout: SIM_LAYOUT });
    const loader = new RockUsbLoader(x.device);
    const chipMsg = await recipe.fel.checkChip(loader);
    expect(chipMsg).toContain('chip 3326');
    expect(chipMsg).toContain('Copy A stock, Copy B stock');

    await recipe.fel.boot(loader, [], () => {});
    expect(await isTemporaryLoader(x.copyA())).toBe(true);
    expect(await isTemporaryLoader(x.copyB())).toBe(false);
    expect(x.device.unlocked).toBe(true);

    const inst = await RockUsbInstaller.open(x.device, SIM_LAYOUT, temporaryLoader);
    expect(await recipe.checkLayout(inst)).toContain('SONOFF NSPanel Pro (Gen 2)');
  });

  it('recognizes temporary vs stock legacy loader copies', async () => {
    const { stock, temporary } = await loaders(SIM_LAYOUT.loader.copyBytes);
    expect(await isTemporaryLoader(stock)).toBe(false);
    expect(await isTemporaryLoader(temporary)).toBe(true);
  });

  it('declares all required bundle assets including radio modes, tools, and MG24 GBLs', () => {
    const recipe = gen2Recipe({ layout: SIM_LAYOUT });
    expect(recipe.fel.installAssets).toEqual([
      'magisk', 'gen2-rc', 'gen2-frame-sh', 'loader-sh', 'agent-lib-sh',
      'gen2-agent-sh', 'ns-radio-sh', 'ns-serial-bridge', 'ns-modes-sh',
      'ns-radio-tool', 'ns-otbr-agent', 'ns-ot-ctl', 'gen2-ncp', 'gen2-rcp',
      'gen2-router', 'update-sh', 'firstboot-sh', 'xl-verify', 'bundle-keys',
    ]);
    expect(recipe.fel.optionalInstallAssets).toEqual(['xl-rro-hotspot-name', 'xl-rro-boot-strings']);
    expect(recipe.fel.brandingAssets).toEqual(['gen2-bootanimation', 'gen2-splash']);
    expect(recipe.backup.idPrefix).toBe('sonoff-gen2-backup');
    expect(recipe.backup.db).toBe('sonoff-gen2-backups');
  });
});
