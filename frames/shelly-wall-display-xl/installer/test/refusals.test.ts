// What stops the install before it writes, and what a failed write leaves: the refusal points kiln/AGENTS.md keeps from
// the CLI (wrong chip, unexpected layout, a backup boot already patched), and this frame's own (a Copy A that is neither
// stock nor Kiln's, a read back that differs, a temporary loader that didn't start).
import { BackupRefused, InstallFlow, LOADER_PUT_BACK, RockUsbInstaller, RockUsbLoader, checkRockUsbLayout } from '@glassworks/kiln-core';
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

describe('loader checkpoint before the first Copy A write (#5179)', () => {
  it('saves and verifies the stock loader checkpoint strictly before the first USB write', async () => {
    const x = await fakeXl();
    const w = world(x);
    const flow = new InstallFlow(testRecipe(x), { ...w.deps, branding: false }, w.ui);
    await flow.bootFromFel(w.loader());
    expect(w.r.checkpoints).toHaveLength(1);
    const cp = w.r.checkpoints.at(0);
    expect(cp?.meta.checkpoint).toBe(true);
    expect(cp?.files.map((f) => f.part)).toEqual(['uboot_a']);
    const cpData = cp?.files.at(0)?.data;
    expect(cpData ? equal(cpData, x.stock) : false).toBe(true);
    const firstWrite = w.r.usb.findIndex((e) => e.kind === 'write');
    expect(firstWrite).toBeGreaterThan(0);
    expect(cp?.usbCount).toBeLessThanOrEqual(firstWrite);
    expect(equal(x.copyB(), x.stock)).toBe(true);
  });

  it('stops with zero USB writes on Install and Undo if checkpoint save or read-back fails', async () => {
    for (const forUndo of [false, true]) {
      // Missing / unreadable read-back
      const x1 = await fakeXl();
      const w1 = world(x1);
      w1.deps.backups.files = async () => [];
      const flow1 = new InstallFlow(testRecipe(x1), w1.deps, w1.ui);
      const err1 = await flow1.bootFromFel(w1.loader(), { forUndo }).catch((e: unknown) => e);
      expect(err1).toBeInstanceOf(BackupRefused);
      expect((err1 as Error).message).toBe('The saved loader does not match the panel. Nothing was written.');
      noWrites(w1.r.usb);
      expect(equal(x1.copyA(), x1.stock)).toBe(true);
      expect(equal(x1.copyB(), x1.stock)).toBe(true);
      expect(x1.device.resetLog).toEqual([]);

      // Corrupted read-back
      const x2 = await fakeXl();
      const w2 = world(x2);
      const origFiles = w2.deps.backups.files;
      w2.deps.backups.files = async (meta) => {
        const list = await origFiles(meta);
        return list.map((f) => {
          const bad = f.data.slice();
          bad[0] = (bad.at(0) ?? 0) ^ 0xff;
          return { ...f, data: bad };
        });
      };
      const flow2 = new InstallFlow(testRecipe(x2), w2.deps, w2.ui);
      const err2 = await flow2.bootFromFel(w2.loader(), { forUndo }).catch((e: unknown) => e);
      expect(err2).toBeInstanceOf(BackupRefused);
      expect((err2 as Error).message).toBe('The saved loader does not match the panel. Nothing was written.');
      noWrites(w2.r.usb);
      expect(equal(x2.copyA(), x2.stock)).toBe(true);
      expect(equal(x2.copyB(), x2.stock)).toBe(true);

      // Browser storage save throws -> wrapped in BackupRefused with cause + log, zero USB writes
      const x3 = await fakeXl();
      const w3 = world(x3);
      const quotaErr = new Error('QuotaExceededError');
      w3.deps.backups.save = async () => { throw quotaErr; };
      const flow3 = new InstallFlow(testRecipe(x3), w3.deps, w3.ui);
      const err3 = await flow3.bootFromFel(w3.loader(), { forUndo }).catch((e: unknown) => e);
      expect(err3).toBeInstanceOf(BackupRefused);
      expect((err3 as Error).message).toBe('Could not save the loader in browser storage. Nothing was written.');
      expect((err3 as Error).cause).toBe(quotaErr);
      expect(w3.r.logs.some((l) => l.includes('QuotaExceededError'))).toBe(true);
      noWrites(w3.r.usb);
      expect(equal(x3.copyA(), x3.stock)).toBe(true);
      expect(equal(x3.copyB(), x3.stock)).toBe(true);
    }
  });

  it('reuses confirmed Undo loader copy on a full browser, reuses an earlier checkpoint, skips damaged copies, verifies Undo read-back before first write, and handles temporary Copy A', async () => {
    // 1. Full store + Undo with a backup that has the same loader -> goes on, nothing saved
    const xFull = await fakeXl();
    const wFull = world(xFull);
    wFull.deps.backups.save = async () => { throw new Error('QuotaExceededError'); };
    wFull.deps.backups.list = async () => { throw new Error('storage blocked'); };
    const flowFull = new InstallFlow(testRecipe(xFull), wFull.deps, wFull.ui);
    await flowFull.bootFromFel(wFull.loader(), { forUndo: true, have: new Map([['uboot_a', xFull.stock.slice()]]) });
    expect(wFull.r.checkpoints).toHaveLength(0);
    expect(wFull.r.logs.some((l) => l.includes('already verified in the chosen backup'))).toBe(true);
    expect(equal(xFull.copyA(), xFull.temporary)).toBe(true);
    expect(equal(xFull.copyB(), xFull.stock)).toBe(true);

    // 2. Second connect reuses the first checkpoint (one record after two connects)
    const x2 = await fakeXl();
    const w2 = world(x2);
    const flow2 = new InstallFlow(testRecipe(x2), { ...w2.deps, branding: false }, w2.ui);
    await flow2.bootFromFel(w2.loader());
    expect(w2.r.checkpoints).toHaveLength(1);
    // Reconnect (Copy A is now already temporary): reuses the same checkpoint, saves no second record, Copy B stays stock
    await flow2.bootFromFel(w2.loader());
    expect(w2.r.checkpoints).toHaveLength(1);
    expect(w2.r.logs.some((l) => l.includes('already saved in this browser'))).toBe(true);
    expect(equal(x2.copyA(), x2.temporary)).toBe(true);
    expect(equal(x2.copyB(), x2.stock)).toBe(true);

    // 3. Damaged stored copy is skipped and a fresh checkpoint is saved and verified
    const x3 = await fakeXl();
    const w3 = world(x3);
    const flow3 = new InstallFlow(testRecipe(x3), { ...w3.deps, branding: false }, w3.ui);
    await flow3.bootFromFel(w3.loader());
    expect(w3.r.checkpoints).toHaveLength(1);
    const firstCp = w3.r.checkpoints.at(0);
    const firstFile = firstCp?.files.at(0);
    if (!firstFile) throw new Error('missing checkpoint file');
    // Corrupt the stored bytes of the first checkpoint in place (keeping its recorded hash in meta)
    firstFile.data[0] = (firstFile.data.at(0) ?? 0) ^ 0xff;
    await flow3.bootFromFel(w3.loader());
    expect(w3.r.checkpoints).toHaveLength(2);
    const secondFile = w3.r.checkpoints.at(1)?.files.at(0);
    expect(secondFile ? equal(secondFile.data, x3.stock) : false).toBe(true);

    // 4. Successful Undo checkpoint (when have lacks uboot_a) reads back strictly before the first USB write
    const x4 = await fakeXl();
    const w4 = world(x4);
    let readBackUsbCount = -1;
    const origFiles4 = w4.deps.backups.files;
    w4.deps.backups.files = async (meta) => {
      readBackUsbCount = w4.r.usb.length;
      return origFiles4(meta);
    };
    const flow4 = new InstallFlow(testRecipe(x4), w4.deps, w4.ui);
    await flow4.bootFromFel(w4.loader(), { forUndo: true });
    expect(w4.r.checkpoints).toHaveLength(1);
    const firstWrite4 = w4.r.usb.findIndex((e) => e.kind === 'write');
    expect(firstWrite4).toBeGreaterThan(0);
    expect(readBackUsbCount).toBeGreaterThanOrEqual(0);
    expect(readBackUsbCount).toBeLessThanOrEqual(firstWrite4);
    expect(equal(x4.copyB(), x4.stock)).toBe(true);

    // 5. Copy A already temporary on fresh store -> checkpoint still saves stock Copy B cleanly with zero new writes
    const xTemp = await fakeXl();
    const wTemp = world(xTemp);
    // Start with Copy A already equal to temporary loader
    await new InstallFlow(testRecipe(xTemp), { ...world(xTemp).deps, branding: false }, world(xTemp).ui).bootFromFel(wTemp.loader());
    wTemp.r.usb.length = 0;
    const flowTemp = new InstallFlow(testRecipe(xTemp), wTemp.deps, wTemp.ui);
    await flowTemp.bootFromFel(wTemp.loader(), { forUndo: true });
    expect(wTemp.r.checkpoints).toHaveLength(1);
    expect(equal(wTemp.r.checkpoints.at(0)?.files.at(0)?.data ?? new Uint8Array(), xTemp.stock)).toBe(true);
    noWrites(wTemp.r.usb);
  });
});
