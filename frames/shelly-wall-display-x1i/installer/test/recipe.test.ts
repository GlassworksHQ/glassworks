import { describe, expect, it } from 'vitest';
import { RockUsbInstaller, RockUsbLoader } from '@glassworks/kiln-core';
import { SIM_LAYOUT } from '../src/layout';
import { isTemporaryLoader, temporaryLoader, x1iRecipe } from '../src/recipe';
import { fakeX1i, loaders } from './fakes';

describe('x1iRecipe', () => {
  it('lifts the 32 MiB read wall on Copy A only and verifies partition sizes', async () => {
    const x = await fakeX1i({ layout: SIM_LAYOUT });
    const recipe = x1iRecipe({ layout: SIM_LAYOUT });
    const loader = new RockUsbLoader(x.device);
    const chipMsg = await recipe.fel.checkChip(loader);
    expect(chipMsg).toContain('chip 3326');
    expect(chipMsg).toContain('Copy A stock, Copy B stock');

    await recipe.fel.boot(loader, [], () => {});
    expect(await isTemporaryLoader(x.copyA())).toBe(true);
    expect(await isTemporaryLoader(x.copyB())).toBe(false);
    expect(x.device.unlocked).toBe(true);

    const inst = await RockUsbInstaller.open(x.device, SIM_LAYOUT, temporaryLoader);
    expect(await recipe.checkLayout(inst)).toContain('Wall Display X1i');
  });

  it('recognizes temporary vs stock legacy loader copies', async () => {
    const { stock, temporary } = await loaders(SIM_LAYOUT.loader.copyBytes);
    expect(await isTemporaryLoader(stock)).toBe(false);
    expect(await isTemporaryLoader(temporary)).toBe(true);
  });
});
