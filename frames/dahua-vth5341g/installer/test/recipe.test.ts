import { RockUsbDirectInstaller, RockUsbMaskromLoader } from '@glassworks/kiln-core';
import { describe, expect, it } from 'vitest';
import { SIM_LAYOUT } from '../src/layout';
import { vthRecipe } from '../src/recipe';
import { fakeVth } from './fakes';

describe('Dahua VTH5341G-W MaskROM -> direct stock U-Boot Loader recipe', () => {
  it('hands off from MaskROM via RAM ddr+usbplug and opens direct installer without touching uboot', async () => {
    const vth = await fakeVth({ layout: SIM_LAYOUT, startInMaskrom: true });
    const recipe = vthRecipe({ layout: SIM_LAYOUT });
    const loader = new RockUsbMaskromLoader(vth.device, async () => {});

    expect(await recipe.fel.checkChip(loader)).toContain('MaskROM ready');
    await recipe.fel.boot(loader, [new Uint8Array(4096), new Uint8Array(8192)], () => {});
    expect(vth.device.controlCalls).toBeGreaterThanOrEqual(4);
    expect(vth.device.isMaskrom).toBe(false);

    const installer = await RockUsbDirectInstaller.open(vth.device, SIM_LAYOUT);
    expect(await recipe.checkLayout(installer)).toContain('Dahua VTH5341G-W');
    const bootRead = await installer.readPartition('boot');
    expect(bootRead).toEqual(vth.boot);
    await expect(installer.flashVerified('uboot', new Uint8Array(512))).rejects.toThrow(/doesn't write uboot/);
  });
});
