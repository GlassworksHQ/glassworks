// What stops the install before it writes, and what a failed write leaves: the refusal points kiln/AGENTS.md keeps from
// the CLI (wrong chip, unexpected layout, a backup boot already patched), and this frame's own (a Copy A that is neither
// stock nor Kiln's, a read back that differs, a temporary loader that didn't start).
import { InstallFlow, LOADER_PUT_BACK, RockUsbInstaller, RockUsbLoader, checkRockUsbLayout } from '@glassworks/kiln-core';
import { parseGpt } from '@glassworks/rockusb';
import { describe, expect, it } from 'vitest';
import { SIM_LAYOUT, XL_LAYOUT } from '../src/layout';
import { temporaryLoader } from '../src/recipe';
import { fakeXl, gptFor } from './fakes';
import { install, testRecipe, watched, world, type UsbEvent } from './run';

const equal = (a: Uint8Array, b: Uint8Array) => a.length === b.length && a.every((x, i) => x === b[i]);
const noWrites = (usb: UsbEvent[]) => expect(usb.filter((e) => e.kind === 'write')).toEqual([]);

describe('before anything is written', () => {
  it('refuses another chip', async () => {
    const x = await fakeXl({ chip: '3399' });
    const usb: UsbEvent[] = [];
    await expect(new RockUsbLoader(watched(x, usb)).read(x.layout, temporaryLoader)).rejects.toThrow(/the chip says 3399, not 3566 or 3568.*nothing was changed/);
    noWrites(usb);
  });

  it('refuses a layout that isn\'t the panel\'s', async () => {
    const x = await fakeXl({ gpt: gptFor(SIM_LAYOUT, { boot: { startLba: 0xc900, sectors: 1024 } }) });
    const usb: UsbEvent[] = [];
    await expect(new RockUsbLoader(watched(x, usb)).read(x.layout, temporaryLoader)).rejects.toThrow(/boot is at LBA 0xc900.*nothing was changed/);
    noWrites(usb);
  });

  it('refuses a missing partition table', async () => {
    const x = await fakeXl({ gpt: new Uint8Array(1024) });
    const usb: UsbEvent[] = [];
    await expect(new RockUsbLoader(watched(x, usb)).read(x.layout, temporaryLoader)).rejects.toThrow(/partition table can't be read/);
    noWrites(usb);
  });

  it('refuses a Copy A that is neither stock nor Kiln\'s temporary loader', async () => {
    const x = await fakeXl({ copyA: 'other' });
    const before = x.copyA();
    const usb: UsbEvent[] = [];
    await expect(new RockUsbLoader(watched(x, usb)).read(x.layout, temporaryLoader)).rejects.toThrow(/neither the stock loader.*nor Kiln's temporary one/);
    noWrites(usb);
    await expect(install(x)).rejects.toThrow(/neither the stock loader/);
    expect(equal(x.copyA(), before)).toBe(true);
    expect(x.device.resetLog).toEqual([]);
  });

  it('checks the real panel\'s layout as research/hardware.md reads it', () => {
    expect(checkRockUsbLayout(parseGpt(gptFor(XL_LAYOUT)), XL_LAYOUT)).toMatch(/^partition layout OK/);
    expect(() => checkRockUsbLayout(parseGpt(gptFor(XL_LAYOUT, { recovery: { startLba: 0x20800, sectors: 1 } })), XL_LAYOUT)).toThrow(/recovery/);
    expect(XL_LAYOUT.parts.boot).toEqual({ startLba: 51200, sectors: 81920 }); // 40 MiB
    expect(XL_LAYOUT.parts.recovery).toEqual({ startLba: 133120, sectors: 262144 }); // 128 MiB
    expect(XL_LAYOUT.parts.misc).toEqual({ startLba: 32768, sectors: 8192 }); // 16 MiB in, 4 MiB: under the read wall
    expect(XL_LAYOUT.writable).toEqual(['boot']);
  });
});

describe('a write that doesn\'t read back', () => {
  it('stops at the temporary loader, with Copy B still stock and no restart', async () => {
    const x = await fakeXl({ faults: { corruptWrite: true } });
    await expect(install(x)).rejects.toThrow(/read-back mismatch/);
    expect(equal(x.copyB(), x.stock)).toBe(true);
    expect(x.device.resetLog).toEqual([]);
  });
});

describe('the installer link', () => {
  it('won\'t open on a stock Copy A, or while reads past the wall are still filled', async () => {
    const x = await fakeXl();
    await expect(RockUsbInstaller.open(watched(x, []), x.layout, temporaryLoader)).rejects.toThrow(/didn't start Kiln's temporary loader \(Copy A is stock\)/);
    // the temporary loader is on flash but the panel hasn't restarted into it: the wall is still up
    const y = await fakeXl({ copyA: 'temporary' });
    await expect(RockUsbInstaller.open(watched(y, []), y.layout, temporaryLoader)).rejects.toThrow(/still come back filled \(0xcc\)/);
  });

  it('writes only boot, never more than its partition, and Copy A only with the stock loader', async () => {
    const x = await fakeXl({ copyA: 'temporary' });
    const usb: UsbEvent[] = [];
    const t = watched(x, usb);
    await new RockUsbLoader(t).dev.reset(0); // the restart into the temporary loader
    const link = await RockUsbInstaller.open(t, x.layout, temporaryLoader);
    await expect(link.flashVerified('recovery', new Uint8Array(512))).rejects.toThrow(/doesn't write recovery/);
    await expect(link.flashVerified('vbmeta', new Uint8Array(512))).rejects.toThrow(/doesn't write vbmeta/);
    await expect(link.flashVerified('uboot', new Uint8Array(512))).rejects.toThrow(/doesn't write uboot/);
    await expect(link.flashVerified('boot', new Uint8Array(x.boot.length + 512))).rejects.toThrow(/more than its/);
    await expect(link.flashVerified('uboot_a', x.temporary)).rejects.toThrow(/not the stock loader/);
    noWrites(usb);
  });

  it('restores Copy A to stock and reboots when backup fails before touching boot', async () => {
    const x = await fakeXl();
    const bootBefore = x.boot.slice();
    const w = world(x);
    const flow = new InstallFlow(testRecipe(x), w.deps, w.ui);
    await flow.bootFromFel(new RockUsbLoader(w.transport));
    const link = await flow.connectFastboot();
    // Corrupt the second boot read so backup verification fails before backups.save() or any boot write.
    let bootReads = 0;
    const origRead = link.readPartition.bind(link);
    link.readPartition = async (name, onProgress) => {
      const data = await origRead(name, onProgress);
      if (name === 'boot' && ++bootReads === 2) {
        const flipped = data.slice();
        flipped[0] = (flipped[0]! ^ 0xff);
        return flipped;
      }
      return data;
    };
    await expect(flow.install(link)).rejects.toThrow(/two reads of boot differ/);
    expect(w.r.saved).toEqual([]);
    expect(equal(x.copyA(), x.stock)).toBe(true);
    expect(equal(x.copyB(), x.stock)).toBe(true);
    expect(equal(x.part('boot'), bootBefore)).toBe(true);
    expect(x.device.resetLog).toHaveLength(2);
    expect(w.r.logs.some((l) => l.includes('uboot_a restored to stock and verified'))).toBe(true);
    expect(w.r.logs.at(-1)?.endsWith(LOADER_PUT_BACK)).toBe(true);
  });

  it('keeps the temporary loader intact when boot flashing fails so recovery stays reachable', async () => {
    const x = await fakeXl();
    const w = world(x);
    const flow = new InstallFlow(testRecipe(x), { ...w.deps, branding: false }, w.ui);
    await flow.bootFromFel(new RockUsbLoader(w.transport));
    const link = await flow.connectFastboot();
    const origFlash = link.flashVerified.bind(link);
    link.flashVerified = async (name, data, onProgress) => {
      if (name === 'boot') throw new Error('simulated boot write failure');
      return origFlash(name, data, onProgress);
    };
    await expect(flow.install(link)).rejects.toThrow(/simulated boot write failure/);
    // Copy A must remain the temporary loader so Loader access stays available after an incomplete boot write.
    expect(equal(x.copyA(), x.temporary)).toBe(true);
    expect(equal(x.copyB(), x.stock)).toBe(true);
    expect(x.device.resetLog).toHaveLength(1);
    expect(w.r.logs.some((l) => l.endsWith(LOADER_PUT_BACK))).toBe(false);
  });
});
